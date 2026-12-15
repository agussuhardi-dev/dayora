package main

import (
	"bytes"
	"context"
	"encoding/json"
	"fmt"
	"image"
	"image/png"
	"io"
	"net/http"
	"net/http/cookiejar"
	"net/http/httptest"
	"net/url"
	"os"
	"slices"
	"strconv"
	"strings"
	"testing"
	"time"

	"dev.agussuhardi.dayora/internal/identity"
	"dev.agussuhardi.dayora/migrations"
	"github.com/jackc/pgx/v5/pgxpool"
)

func TestFreshDatabaseAndHTTP(t *testing.T) {
	dsn := os.Getenv("DAYORA_GO_TEST_DATABASE_URL")
	if dsn == "" {
		t.Skip("set DAYORA_GO_TEST_DATABASE_URL to a disposable empty PostgreSQL database")
	}
	ctx := t.Context()
	pool, err := pgxpool.New(ctx, dsn)
	if err != nil {
		t.Fatal(err)
	}
	defer pool.Close()

	// A fresh development database can be reused for a subsequent test run.
	for range 2 {
		if err := migrations.Apply(ctx, pool); err != nil {
			t.Fatal(err)
		}
	}
	if err := migrations.Verify(ctx, pool); err != nil {
		t.Fatal(err)
	}
	var templateCount int
	if err := pool.QueryRow(ctx, "select count(*) from habit_template").Scan(&templateCount); err != nil || templateCount < 60 {
		t.Fatalf("habit templates = %d, error = %v", templateCount, err)
	}

	handler, err := newHandler(pool, false)
	if err != nil {
		t.Fatal(err)
	}
	server := httptest.NewServer(handler)
	defer server.Close()
	first := newBrowser(t, server.URL)
	second := newBrowser(t, server.URL)
	first.call("GET", "/actuator/health", "", "", 200)
	first.call("GET", "/api/auth/me", "", "", 401)
	first.call("POST", "/api/auth/login", "username=unknown", "application/x-www-form-urlencoded", 403)
	first.refreshCSRF()

	var testID string
	if err := pool.QueryRow(ctx, "select gen_random_uuid()::text").Scan(&testID); err != nil {
		t.Fatal(err)
	}
	username := "go-integration-" + testID
	input, err := json.Marshal(map[string]string{"username": username, "password": "fresh test password", "timezone": "Asia/Makassar"})
	if err != nil {
		t.Fatal(err)
	}
	var account struct{ ID string }
	decode(t, first.call("POST", "/api/auth/register", string(input), "application/json", 201), &account)
	form := url.Values{"username": {username}, "password": {"fresh test password"}}.Encode()
	first.call("POST", "/api/auth/login", form, "application/x-www-form-urlencoded", 204)
	first.refreshCSRF()
	first.call("GET", "/api/push/config", "", "", 200)
	first.call("PUT", "/api/push/token", `{"token":"first-device-token","platform":"WEB"}`, "application/json", 204)
	second.refreshCSRF()
	second.call("POST", "/api/auth/login", form, "application/x-www-form-urlencoded", 204)
	second.refreshCSRF()
	second.call("PUT", "/api/push/token", `{"token":"second-device-token"}`, "application/json", 204)
	second.call("POST", "/api/auth/activity", "", "", 204)

	var secondSession struct{ ID, SessionKey string }
	decode(t, second.call("GET", "/api/auth/me", "", "", 200), &secondSession)
	if secondSession.ID != account.ID || secondSession.SessionKey == "" {
		t.Fatalf("unexpected session %+v", secondSession)
	}
	first.call("GET", "/api/auth/sessions", "", "", 200)
	first.call("DELETE", "/api/auth/sessions/"+secondSession.SessionKey, "", "", 204)
	second.call("GET", "/api/auth/me", "", "", 401)
	var revoked int
	if err := pool.QueryRow(ctx, `select count(*) from push_job where owner_id=$1 and payload->>'sessionKey'=$2
		and token='second-device-token'`, account.ID, secondSession.SessionKey).Scan(&revoked); err != nil || revoked != 1 {
		t.Fatalf("session revocation notifications = %d, error = %v", revoked, err)
	}

	var defaults struct {
		Revision int64
		Settings json.RawMessage
	}
	checkAndroidQRSignIn(t, pool, first, account.ID)
	decode(t, first.call("GET", "/api/settings", "", "", 200), &defaults)
	settings := `{"revision":0,"settings":` + strings.Replace(string(defaults.Settings), `"cyclesBeforeLongBreak":4,`, "", 1) + `}`
	savedSettings := first.call("PUT", "/api/settings", settings, "application/json", 200)
	if !strings.Contains(string(savedSettings), `"cyclesBeforeLongBreak":4`) {
		t.Fatalf("missing legacy settings default: %s", savedSettings)
	}
	first.call("PUT", "/api/settings", settings, "application/json", 409)
	var templates []struct{ Code string }
	decode(t, first.call("GET", "/api/habits/templates", "", "", 200), &templates)
	if len(templates) != templateCount {
		t.Fatalf("expected %d templates, got %d", templateCount, len(templates))
	}
	templateCodes := make(map[string]bool, len(templates))
	for _, template := range templates {
		templateCodes[template.Code] = true
	}
	for _, code := range []string{
		"prayer_fajr", "prayer_dhuhr", "prayer_asr", "prayer_maghrib", "prayer_isha", "prayer_duha",
		"short_break", "screen_break", "make_bed",
	} {
		if !templateCodes[code] {
			t.Errorf("missing habit template %q", code)
		}
	}

	var spaces []struct{ Name string }
	decode(t, first.call("GET", "/api/workspaces", "", "", 200), &spaces)
	if len(spaces) != 1 || spaces[0].Name != "Personal" {
		t.Fatalf("workspaces = %+v", spaces)
	}
	var workspace string
	var createdWorkspace struct{ ID string }
	decode(t, first.call("POST", "/api/workspaces", `{"name":"Analytics fixture"}`, "application/json", 201), &createdWorkspace)
	workspace = createdWorkspace.ID
	projectPath := "/api/workspaces/" + workspace + "/projects"
	syncQuery := "?deviceId=" + testID
	first.call("GET", "/api/sync/pull"+syncQuery+"&cursor=0", "", "", 400)
	type syncPage struct {
		Cursor  int64
		HasMore bool
		Changes []struct {
			EntityType, EntityID string
			Deleted              bool
		}
	}
	var bootstrap syncPage
	decode(t, first.call("GET", "/api/sync/bootstrap"+syncQuery, "", "", 200), &bootstrap)
	if bootstrap.Cursor == 0 || len(bootstrap.Changes) == 0 || bootstrap.HasMore {
		t.Fatalf("bootstrap = %+v", bootstrap)
	}
	type project struct {
		ID       string
		Archived bool
		Revision int64
	}
	var projects []project
	decode(t, first.call("GET", projectPath, "", "", 200), &projects)
	if projects == nil || len(projects) != 0 {
		t.Fatalf("expected empty project array, got %#v", projects)
	}
	var saved project
	decode(t, first.call("POST", projectPath, `{"name":"Project","archived":true}`, "application/json", 201), &saved)
	itemPath := projectPath + "/" + saved.ID
	decode(t, first.call("PUT", itemPath+"?baseRevision=1", `{"name":"Renamed"}`, "application/json", 200), &saved)
	if !saved.Archived || saved.Revision != 2 {
		t.Fatalf("updated project = %+v", saved)
	}
	first.call("DELETE", itemPath+"?baseRevision=1", "", "", 409)
	first.call("DELETE", itemPath+"?baseRevision=2", "", "", 204)
	first.call("GET", itemPath, "", "", 404)
	var deleted bool
	if err := pool.QueryRow(ctx, `select deleted from sync_entity where owner_id=$1 and entity_type='PROJECT' and entity_id=$2`,
		account.ID, saved.ID).Scan(&deleted); err != nil || !deleted {
		t.Fatalf("project tombstone = %t, error = %v", deleted, err)
	}
	var pull syncPage
	decode(t, first.call("GET", "/api/sync/pull"+syncQuery+"&limit=1&cursor="+strconv.FormatInt(bootstrap.Cursor, 10),
		"", "", 200), &pull)
	if len(pull.Changes) != 1 || pull.Cursor <= bootstrap.Cursor || !pull.HasMore || pull.Changes[0].EntityType != "PROJECT" {
		t.Fatalf("pull = %+v", pull)
	}
	decode(t, first.call("GET", "/api/sync/pull"+syncQuery+"&cursor="+strconv.FormatInt(pull.Cursor, 10), "", "", 200), &pull)
	if len(pull.Changes) != 2 || pull.HasMore || !pull.Changes[1].Deleted || pull.Changes[1].EntityID != saved.ID {
		t.Fatalf("remaining changes = %+v", pull)
	}
	checkPlanningAndPush(t, first, pool, account.ID, workspace, testID)
	execSQL(t, pool, ctx, `insert into time_entry(id, owner_id, workspace_id, source, duration_seconds, started_at, ended_at)
		values (gen_random_uuid(), $1, $2, 'MANUAL', 1800, '2024-12-02T15:45:00Z', '2024-12-02T16:15:00Z')`, account.ID, workspace)
	execSQL(t, pool, ctx, `insert into habit_log(habit_id, owner_id, completed_date)
		select id, owner_id, '2024-12-03' from habit where owner_id=$1 and preset_key='SLEEP'`, account.ID)
	execSQL(t, pool, ctx, `insert into habit_timer(id, habit_id, owner_id, started_at, ended_at)
		select gen_random_uuid(), id, owner_id, '2024-12-03T08:00:00Z', '2024-12-03T08:01:00Z'
		from habit where owner_id=$1 and preset_key='SLEEP'`, account.ID)
	var namedHabits struct {
		Details []struct{ Kind, Key, Label, Mode string }
	}
	decode(t, first.call("GET", "/api/activity/coverage?date=2024-12-03&timezone=UTC&detail=true", "", "", 200), &namedHabits)
	var sleepID, sleepName string
	if err := pool.QueryRow(ctx, "select id::text,name from habit where owner_id=$1 and preset_key='SLEEP'", account.ID).Scan(&sleepID, &sleepName); err != nil {
		t.Fatal(err)
	}
	if len(namedHabits.Details) != 3 || namedHabits.Details[1].Kind != "HABIT" ||
		namedHabits.Details[1].Key != sleepID || namedHabits.Details[1].Label != sleepName {
		t.Fatalf("named habit coverage = %+v", namedHabits)
	}
	execSQL(t, pool, ctx, `insert into focus_session
		(id, owner_id, workspace_id, state, duration_seconds, active_duration_seconds, started_at, ended_at, mode, phase)
		values
		(gen_random_uuid(), $1, $2, 'CANCELLED', 1500, 120, '2024-12-03T09:00:00Z', '2024-12-03T09:02:00Z', 'POMODORO', 'FOCUS'),
		(gen_random_uuid(), $1, $2, 'COMPLETED', 300, 300, '2024-12-03T09:05:00Z', '2024-12-03T09:10:00Z', 'POMODORO', 'SHORT_BREAK'),
		(gen_random_uuid(), $1, $2, 'CANCELLED', 900, 60, '2024-12-03T09:15:00Z', '2024-12-03T09:16:00Z', 'POMODORO', 'LONG_BREAK')`, account.ID, workspace)
	execSQL(t, pool, ctx, `with linked as (
		update focus_session set habit_id=$2 where owner_id=$1 and started_at='2024-12-03T09:00:00Z'
		returning id,owner_id,workspace_id,started_at,ended_at
	) insert into activity_focus_period(owner_id,workspace_id,session_id,started_at,expires_at,ended_at)
		select owner_id,workspace_id,id,started_at,ended_at,ended_at from linked`, account.ID, sleepID)
	decode(t, first.call("GET", "/api/activity/coverage?date=2024-12-03&timezone=UTC&detail=true", "", "", 200), &namedHabits)
	if len(namedHabits.Details) != 5 || namedHabits.Details[3].Kind != "FOCUS" ||
		namedHabits.Details[3].Label != "Focus · "+sleepName || namedHabits.Details[3].Mode != "POMODORO" {
		t.Fatalf("named focus coverage = %+v", namedHabits)
	}

	query := "?from=2024-12-02&to=2024-12-04&timezone=Asia%2FMakassar&workspaceId=" + workspace
	var summary struct{ ManualSeconds, CompletedHabits, FocusHistorySeconds, BreakSeconds, HabitSeconds, HabitHistorySeconds int64 }
	decode(t, first.call("GET", "/api/analytics/summary"+query, "", "", 200), &summary)
	if summary.ManualSeconds != 1800 || summary.CompletedHabits != 1 ||
		summary.FocusHistorySeconds != 120 || summary.BreakSeconds != 360 ||
		summary.HabitSeconds != 0 || summary.HabitHistorySeconds != 60 {
		t.Fatalf("summary = %+v", summary)
	}
	var days []struct {
		Date                           string
		ManualSeconds, CompletedHabits int64
	}
	decode(t, first.call("GET", "/api/analytics/daily"+query, "", "", 200), &days)
	if len(days) != 3 || days[0].Date != "2024-12-02" || days[0].ManualSeconds != 900 ||
		days[1].ManualSeconds != 900 || days[1].CompletedHabits != 1 || days[2].ManualSeconds != 0 {
		t.Fatalf("daily = %+v", days)
	}
	first.call("GET", "/api/analytics/daily?from=2026-01-01&to=2027-01-02", "", "", 400)
	first.call("GET", "/api/analytics/summary?from=2024-12-02&to=2024-12-04&workspaceId="+testID, "", "", 400)
	checkActivity(t, first, testID)
	checkDesktopAgent(t, first, pool, testID)
	checkAdmin(t, first, pool, server.URL, testID)
	first.call("POST", "/api/auth/logout", "", "", 204)
	first.call("GET", "/api/auth/me", "", "", 401)
}

func checkAndroidQRSignIn(t *testing.T, pool *pgxpool.Pool, web *browser, accountID string) {
	t.Helper()
	const path = "/api/auth/android-qr"
	const verifier = "phone-verifier-12345678901234567890123456789"
	phone := newBrowser(t, web.url)
	phone.refreshCSRF()
	phone.call("POST", path, "{}", "application/json", 401)

	var code struct{ ID, Challenge string }
	decode(t, web.call("POST", path, "{}", "application/json", 201), &code)
	pairing := path + "/" + code.ID
	exchange := func(secret string, status int) []byte {
		input, err := json.Marshal(map[string]string{"challenge": code.Challenge, "verifier": secret})
		if err != nil {
			t.Fatal(err)
		}
		return phone.call("POST", path+"/exchange", string(input), "application/json", status)
	}
	var claim struct{ Confirmation string }
	decode(t, exchange(verifier, 202), &claim)
	phone.call("GET", "/api/auth/me", "", "", 401)
	exchange("other-verifier-12345678901234567890123456789", 404)
	web.call("POST", pairing+"/approve", `{"confirmation":"wrong!"}`, "application/json", 404)
	var waiting struct{ Confirmation string }
	decode(t, web.call("GET", pairing, "", "", 200), &waiting)
	if len(claim.Confirmation) != 6 || waiting.Confirmation != claim.Confirmation {
		t.Fatal("pairing confirmation did not match")
	}
	web.call("POST", pairing+"/approve", `{"confirmation":"`+claim.Confirmation+`"}`, "application/json", 204)
	exchange(verifier, 204)
	var signedIn struct{ ID, SessionKey string }
	decode(t, phone.call("GET", "/api/auth/me", "", "", 200), &signedIn)
	if signedIn.ID != accountID || signedIn.SessionKey == "" {
		t.Fatal("QR sign-in did not create an Android session for the account")
	}
	var complete struct{ Completed bool }
	decode(t, web.call("GET", pairing, "", "", 200), &complete)
	if !complete.Completed {
		t.Fatal("QR sign-in never reached completed state")
	}
	phone.refreshCSRF()
	exchange(verifier, 404)
	web.call("DELETE", "/api/auth/sessions/"+signedIn.SessionKey, "", "", 204)
	phone.call("GET", "/api/auth/me", "", "", 401)

	decode(t, web.call("POST", path, "{}", "application/json", 201), &code)
	execSQL(t, pool, t.Context(), "update android_qr_signin set expires_at=now() where id=$1", code.ID)
	exchange(verifier, 404)
}

func checkDesktopAgent(t *testing.T, browser *browser, pool *pgxpool.Pool, eventID string) {
	t.Helper()
	const agents = "/api/activity/agents"
	var credential struct{ DeviceID, Token string }
	decode(t, browser.call("POST", agents, `{"name":"Desktop test","platform":"MACOS"}`, "application/json", 201), &credential)
	if credential.DeviceID == "" || len(credential.Token) != 43 {
		t.Fatal("expected desktop agent credentials")
	}
	device := agents + "/" + credential.DeviceID
	checkAgentRequest := func(method, path string, want int) {
		t.Helper()
		req, err := http.NewRequestWithContext(t.Context(), method, browser.url+path, nil)
		if err != nil {
			t.Fatal(err)
		}
		req.Header.Set("Authorization", "Bearer "+credential.Token)
		response, err := http.DefaultClient.Do(req)
		if err != nil {
			t.Fatal(err)
		}
		response.Body.Close()
		if response.StatusCode != want {
			t.Fatalf("desktop agent connection: got status %d, want %d", response.StatusCode, want)
		}
	}
	checkPresence := func(wantOnline, wantSeen bool) {
		t.Helper()
		var list []struct {
			ID         string
			Online     bool
			LastSeenAt *time.Time
		}
		decode(t, browser.call("GET", agents, "", "", 200), &list)
		if len(list) != 1 || list[0].ID != credential.DeviceID || list[0].Online != wantOnline || (list[0].LastSeenAt != nil) != wantSeen {
			t.Fatalf("desktop agent presence = %+v, want online=%v seen=%v", list, wantOnline, wantSeen)
		}
	}
	checkPresence(false, false)
	checkAgentRequest("GET", device+"/connection", http.StatusNoContent)
	checkPresence(true, true)
	if _, err := pool.Exec(t.Context(), `update activity_agent_token set last_seen_at=now()-interval '2 minutes' where device_id=$1`, credential.DeviceID); err != nil {
		t.Fatal(err)
	}
	checkPresence(false, true)
	payload := `{"events":[{"id":"` + eventID + `","kind":"USAGE","targetType":"APP","target":"macos.bundle.id.com.dayora.test","appName":"Example game","startedAt":"2026-12-03T10:00:00Z","endedAt":"2026-12-03T10:01:00Z"}]}`
	upload := func(path string, want int) (receipt struct{ Stored, Duplicates int }) {
		t.Helper()
		req, err := http.NewRequestWithContext(t.Context(), "POST", browser.url+path, strings.NewReader(payload))
		if err != nil {
			t.Fatal(err)
		}
		req.Header.Set("Authorization", "Bearer "+credential.Token)
		req.Header.Set("Content-Type", "application/json")
		response, err := http.DefaultClient.Do(req)
		if err != nil {
			t.Fatal(err)
		}
		defer response.Body.Close()
		body, err := io.ReadAll(response.Body)
		if err != nil {
			t.Fatal(err)
		}
		if response.StatusCode != want {
			t.Fatalf("desktop agent upload: got status %d, want %d", response.StatusCode, want)
		}
		if want == http.StatusOK {
			decode(t, body, &receipt)
		}
		return
	}
	upload(agents+"/"+eventID+"/events", 401)
	original := payload
	payload = strings.Replace(payload, "macos.bundle.id.", "windows.app.id.", 1)
	upload(device+"/events", 400)
	payload = original
	if receipt := upload(device+"/events", 200); receipt.Stored != 1 {
		t.Fatalf("desktop agent first upload = %+v", receipt)
	}
	if receipt := upload(device+"/events", 200); receipt.Duplicates != 1 {
		t.Fatalf("desktop agent retry = %+v", receipt)
	}
	var iconPNG bytes.Buffer
	if err := png.Encode(&iconPNG, image.NewRGBA(image.Rect(0, 0, 48, 48))); err != nil {
		t.Fatal(err)
	}
	const appKey = "macos.bundle.id.com.dayora.test"
	iconsJSON, err := json.Marshal(map[string]any{"icons": []map[string]any{{"target": appKey, "png": iconPNG.Bytes()}}})
	if err != nil {
		t.Fatal(err)
	}
	iconRequest, err := http.NewRequestWithContext(t.Context(), "PUT", browser.url+device+"/icons", bytes.NewReader(iconsJSON))
	if err != nil {
		t.Fatal(err)
	}
	iconRequest.Header.Set("Authorization", "Bearer "+credential.Token)
	iconRequest.Header.Set("Content-Type", "application/json")
	iconResult, err := http.DefaultClient.Do(iconRequest)
	if err != nil {
		t.Fatal(err)
	}
	iconResult.Body.Close()
	if iconResult.StatusCode != 204 {
		t.Fatalf("agent app icon upload returned %d", iconResult.StatusCode)
	}
	var icons []struct {
		Target string
		PNG    []byte
	}
	decode(t, browser.call("GET", "/api/activity/icons?targets="+appKey, "", "", 200), &icons)
	if len(icons) != 1 || icons[0].Target != appKey || len(icons[0].PNG) == 0 {
		t.Fatalf("stored agent app icons = %d", len(icons))
	}
	checkAgentRequest("GET", device+"/exclusions", http.StatusOK)
	payload = `{"events":[{"id":"` + eventID + `","kind":"USAGE","targetType":"DOMAIN","target":"example.com","application":"macos.bundle.id.com.google.chrome","appName":"Google Chrome","pageTitle":"Example article","startedAt":"2026-12-03T10:00:20Z","endedAt":"2026-12-03T10:01:20Z"}]}`
	upload(device+"/events", 409) // The existing app event has the same ID but different content.
	var siteID string
	if err := pool.QueryRow(t.Context(), "select gen_random_uuid()::text").Scan(&siteID); err != nil {
		t.Fatal(err)
	}
	payload = strings.Replace(payload, eventID, siteID, 1)
	if receipt := upload(device+"/events", 200); receipt.Stored != 1 {
		t.Fatalf("desktop site upload = %+v", receipt)
	}
	execSQL(t, pool, t.Context(), `insert into activity_site_icon(owner_id,domain,media_type,image)
		select owner_id,'example.com','image/png',decode('89504e470d0a1a0a','hex') from activity_device where id=$1`, credential.DeviceID)
	if icon := browser.call("GET", "/api/activity/site-icons/example.com", "", "", 200); len(icon) != 8 {
		t.Fatalf("cached favicon length = %d", len(icon))
	}
	browser.call("GET", "/api/activity/site-icons/no-record.example", "", "", 404)
	var sites struct {
		Items []struct{ Target, Application, AppName, PageTitle string }
	}
	decode(t, browser.call("GET", "/api/activity/timeline?from=2026-12-03T09:00:00Z&to=2026-12-03T11:00:00Z", "", "", 200), &sites)
	if len(sites.Items) != 2 || sites.Items[0].Target != "example.com" || sites.Items[0].AppName != "Google Chrome" ||
		sites.Items[0].Application != "macos.bundle.id.com.google.chrome" || sites.Items[0].PageTitle != "Example article" {
		t.Fatalf("desktop site timeline = %+v", sites)
	}
	var coverage struct {
		ScreenMillis int64
		Details      []struct{ Kind, Key, Label, Device, PageTitle string }
	}
	decode(t, browser.call("GET", "/api/activity/coverage?date=2026-12-03&timezone=UTC&detail=true", "", "", 200), &coverage)
	if coverage.ScreenMillis != 80000 || len(coverage.Details) != 4 ||
		coverage.Details[1].Label != "Example game" || coverage.Details[2].Key != "example.com" ||
		coverage.Details[2].PageTitle != "Example article" || coverage.Details[3].Kind != "UNKNOWN" {
		t.Fatalf("desktop coverage with overlapping usage = %+v", coverage)
	}
	activityScope := "&deviceId=" + credential.DeviceID + "&category=OTHER"
	reportDates := "?from=2026-12-03&to=2026-12-03&timezone=UTC"
	var scopedReport struct{ Total struct{ TotalMillis int64 } }
	decode(t, browser.call("GET", "/api/activity/report"+reportDates+activityScope+"&respectPrivacy=true", "", "", 200), &scopedReport)
	var scopedDaily []struct{ UsageMillis int64 }
	decode(t, browser.call("GET", "/api/analytics/daily"+reportDates+activityScope, "", "", 200), &scopedDaily)
	var scopedSummary struct{ UsageMillis int64 }
	decode(t, browser.call("GET", "/api/analytics/summary"+reportDates+activityScope, "", "", 200), &scopedSummary)
	decode(t, browser.call("GET", "/api/activity/coverage?date=2026-12-03&timezone=UTC&detail=true"+activityScope, "", "", 200), &coverage)
	if scopedReport.Total.TotalMillis == 0 || len(scopedDaily) != 1 ||
		scopedDaily[0].UsageMillis != scopedReport.Total.TotalMillis ||
		scopedSummary.UsageMillis != scopedReport.Total.TotalMillis || coverage.ScreenMillis != scopedReport.Total.TotalMillis {
		t.Fatalf("scoped Activity and Analytics disagree: activity=%+v daily=%+v summary=%+v coverage=%+v",
			scopedReport, scopedDaily, scopedSummary, coverage)
	}
	browser.call("GET", "/api/analytics/daily"+reportDates+"&category=INVALID", "", "", 400)

	browser.call("POST", "/api/activity/exclusions",
		`{"targetType":"APP","target":"macos.bundle.id.com.google.chrome"}`, "application/json", 200)
	browser.call("GET", "/api/activity/site-icons/example.com", "", "", 404)
	checkTrendUsage := func(expected int64) {
		t.Helper()
		var daily []struct{ UsageMillis int64 }
		decode(t, browser.call("GET", "/api/analytics/daily?from=2026-12-03&to=2026-12-03&timezone=UTC", "", "", 200), &daily)
		if len(daily) != 1 || daily[0].UsageMillis != expected {
			t.Fatalf("analytics trend = %+v, want %d ms", daily, expected)
		}
	}
	checkTrendUsage(60000)
	checkPrivacyReport := func(expected int64, targetCount int) {
		t.Helper()
		var report struct {
			Total   struct{ TotalMillis int64 }
			Targets []struct{ Key string }
		}
		decode(t, browser.call("GET", "/api/activity/report?from=2026-12-03&to=2026-12-03&timezone=UTC&respectPrivacy=true", "", "", 200), &report)
		if report.Total.TotalMillis != expected || len(report.Targets) != targetCount {
			t.Fatalf("privacy-filtered report = %+v, want %d ms and %d targets", report, expected, targetCount)
		}
	}
	checkPrivacyReport(60000, 1)
	decode(t, browser.call("GET", "/api/activity/timeline?from=2026-12-03T09:00:00Z&to=2026-12-03T11:00:00Z&respectPrivacy=true", "", "", 200), &sites)
	if len(sites.Items) != 1 || sites.Items[0].AppName != "Example game" {
		t.Fatalf("privacy-filtered Activity timeline = %+v", sites)
	}
	decode(t, browser.call("GET", "/api/activity/coverage?date=2026-12-03&timezone=UTC", "", "", 200), &coverage)
	if coverage.ScreenMillis != 60000 || len(coverage.Details) != 0 {
		t.Fatalf("privacy-filtered Activity coverage = %+v", coverage)
	}
	decode(t, browser.call("GET", "/api/activity/coverage?date=2026-12-03&timezone=UTC&detail=true", "", "", 200), &coverage)
	if coverage.ScreenMillis != 60000 || len(coverage.Details) != 3 || coverage.Details[2].Kind != "UNKNOWN" {
		t.Fatalf("desktop coverage with excluded browser = %+v", coverage)
	}
	browser.call("DELETE", "/api/activity/exclusions?targetType=APP&target=macos.bundle.id.com.google.chrome", "", "", 204)
	checkTrendUsage(80000)
	checkPrivacyReport(80000, 2)
	decode(t, browser.call("GET", "/api/activity/coverage?date=2026-12-03&timezone=UTC&detail=true", "", "", 200), &coverage)
	if coverage.ScreenMillis != 80000 || len(coverage.Details) != 4 {
		t.Fatalf("desktop coverage after removing exclusion = %+v", coverage)
	}
	phoneEvent := `{"events":[{"id":"` + eventID + `","kind":"USAGE","targetType":"APP","target":"app.morphe.android.youtube","appName":"YouTube (Morphe)","startedAt":"2026-12-03T10:02:00Z","endedAt":"2026-12-03T10:03:00Z"}]}`
	browser.call("POST", "/api/activity/devices/"+eventID+"/events", phoneEvent, "application/json", 200)
	type reportTarget struct{ Key, Label string }
	var combinedReport struct {
		Devices []struct{ Key string }
		Targets []reportTarget
	}
	decode(t, browser.call("GET", "/api/activity/report?from=2026-12-03&to=2026-12-03&timezone=UTC&respectPrivacy=true", "", "", 200), &combinedReport)
	if len(combinedReport.Devices) != 2 || len(combinedReport.Targets) != 3 ||
		!slices.ContainsFunc(combinedReport.Targets, func(target reportTarget) bool {
			return target.Key == "app.morphe.android.youtube" && target.Label == "YouTube (Morphe)"
		}) {
		t.Fatalf("mixed desktop and Android activity report = %+v", combinedReport)
	}
	var concurrentID string
	if err := pool.QueryRow(t.Context(), "select gen_random_uuid()::text").Scan(&concurrentID); err != nil {
		t.Fatal(err)
	}
	concurrent := fmt.Sprintf(`{"events":[{"id":"%s","kind":"USAGE","targetType":"DOMAIN","target":"example.com",
		"application":"%%s","startedAt":"2026-12-02T13:00:00Z","endedAt":"2026-12-02T13:01:00Z"}]}`, concurrentID)
	payload = fmt.Sprintf(concurrent, "macos.bundle.id.com.google.chrome")
	if receipt := upload(device+"/events", 200); receipt.Stored != 1 {
		t.Fatalf("concurrent macOS usage = %+v", receipt)
	}
	browser.call("POST", "/api/activity/devices/"+eventID+"/events", fmt.Sprintf(concurrent, "org.mozilla.firefox"), "application/json", 200)
	var deviceTimeline struct {
		Items []struct{ ID, Target, DeviceID string }
	}
	decode(t, browser.call("GET", "/api/activity/timeline?from=2026-12-02T13:00:00Z&to=2026-12-02T13:01:00Z", "", "", 200), &deviceTimeline)
	if len(deviceTimeline.Items) != 2 || deviceTimeline.Items[0].ID != concurrentID ||
		deviceTimeline.Items[1].ID != concurrentID || deviceTimeline.Items[0].DeviceID == deviceTimeline.Items[1].DeviceID {
		t.Fatalf("concurrent device timeline = %+v", deviceTimeline)
	}
	var concurrentCoverage struct {
		ScreenMillis int64
		Details      []struct{ Key, DeviceID string }
	}
	decode(t, browser.call("GET", "/api/activity/coverage?date=2026-12-02&timezone=UTC&detail=true", "", "", 200), &concurrentCoverage)
	devicesOnSite := map[string]bool{}
	for _, row := range concurrentCoverage.Details {
		if row.Key == "example.com" {
			devicesOnSite[row.DeviceID] = true
		}
	}
	if concurrentCoverage.ScreenMillis != 60000 || !devicesOnSite[credential.DeviceID] || !devicesOnSite[eventID] {
		t.Fatalf("concurrent coverage = %+v", concurrentCoverage)
	}

	const groupsPath = "/api/activity/device-groups"
	groupBody := fmt.Sprintf(`{"name":"User device","deviceIds":["%s","%s"]}`, credential.DeviceID, eventID)
	var group struct {
		ID, Name  string
		DeviceIDs []string
	}
	decode(t, browser.call("POST", groupsPath, groupBody, "application/json", 201), &group)
	if group.ID == "" || len(group.DeviceIDs) != 2 {
		t.Fatalf("device group = %+v", group)
	}
	browser.call("POST", groupsPath, groupBody, "application/json", 409)
	browser.call("PUT", groupsPath+"/"+group.ID, strings.Replace(groupBody, "User device", "Renamed device", 1), "application/json", 200)
	var deviceGroups []struct{ ID, Name string }
	decode(t, browser.call("GET", groupsPath, "", "", 200), &deviceGroups)
	if len(deviceGroups) != 1 || deviceGroups[0].ID != group.ID || deviceGroups[0].Name != "Renamed device" {
		t.Fatalf("saved groups = %+v", deviceGroups)
	}
	groupFilter := "&deviceGroupId=" + group.ID
	var groupReport struct {
		Total        struct{ TotalMillis int64 }
		DeviceGroups []struct {
			Key  string
			Time struct{ TotalMillis int64 }
		}
	}
	decode(t, browser.call("GET", "/api/activity/report?from=2026-12-02&to=2026-12-02&timezone=UTC"+groupFilter, "", "", 200), &groupReport)
	if groupReport.Total.TotalMillis != 60000 || len(groupReport.DeviceGroups) != 1 ||
		groupReport.DeviceGroups[0].Key != group.ID || groupReport.DeviceGroups[0].Time.TotalMillis != 60000 {
		t.Fatalf("grouped device report = %+v", groupReport)
	}
	groupTimeline := "/api/activity/timeline?from=2026-12-02T13:00:00Z&to=2026-12-02T13:01:00Z"
	decode(t, browser.call("GET", groupTimeline+groupFilter, "", "", 200), &deviceTimeline)
	if len(deviceTimeline.Items) != 2 {
		t.Fatalf("grouped device timeline = %+v", deviceTimeline)
	}
	browser.call("GET", groupTimeline+groupFilter+"&deviceId="+eventID, "", "", 400)
	browser.call("DELETE", groupsPath+"/"+group.ID, "", "", 204)
	browser.call("GET", groupTimeline+groupFilter, "", "", 404)
	decode(t, browser.call("GET", groupTimeline, "", "", 200), &deviceTimeline)
	if len(deviceTimeline.Items) != 2 {
		t.Fatalf("device history after ungrouping = %+v", deviceTimeline)
	}

	var sources []struct {
		Platform       string
		LastRecordedAt *time.Time
	}
	decode(t, browser.call("GET", "/api/activity/devices", "", "", 200), &sources)
	for _, platform := range []string{"MACOS", "ANDROID"} {
		if !slices.ContainsFunc(sources, func(source struct {
			Platform       string
			LastRecordedAt *time.Time
		}) bool {
			return source.Platform == platform && source.LastRecordedAt != nil
		}) {
			t.Fatalf("missing last recorded activity for %s: %+v", platform, sources)
		}
	}
	window := "?from=2026-12-03T11:00:00Z&to=2026-12-03T12:00:00Z&deviceId=" + credential.DeviceID
	sendChrome := func(start, end string) string {
		var chunkID string
		if err := pool.QueryRow(t.Context(), "select gen_random_uuid()::text").Scan(&chunkID); err != nil {
			t.Fatal(err)
		}
		payload = `{"events":[{"id":"` + chunkID + `","kind":"USAGE","targetType":"APP","target":"macos.bundle.id.com.google.chrome","startedAt":"` + start + `","endedAt":"` + end + `"}]}`
		if receipt := upload(device+"/events", 200); receipt.Stored != 1 {
			t.Fatalf("desktop checkpoint = %+v", receipt)
		}
		return payload
	}
	firstChunk := sendChrome("2026-12-03T11:00:00Z", "2026-12-03T11:00:10Z")
	secondChunk := sendChrome("2026-12-03T11:00:10Z", "2026-12-03T11:00:20Z")
	sendChrome("2026-12-03T11:00:25Z", "2026-12-03T11:00:35Z")
	for _, retry := range []string{firstChunk, secondChunk} {
		payload = retry
		if receipt := upload(device+"/events", 200); receipt.Duplicates != 1 {
			t.Fatalf("desktop checkpoint retry = %+v", receipt)
		}
	}
	var compacted struct {
		Items []struct{ Time struct{ TotalMillis int64 } }
	}
	decode(t, browser.call("GET", "/api/activity/timeline"+window, "", "", 200), &compacted)
	if len(compacted.Items) != 2 || compacted.Items[0].Time.TotalMillis != 10000 || compacted.Items[1].Time.TotalMillis != 20000 {
		t.Fatalf("compacted Activity = %+v", compacted)
	}
	browser.call("DELETE", "/api/activity/history?from=2026-12-03T11:00:05Z&to=2026-12-03T11:00:15Z&deviceId="+credential.DeviceID, "", "", 200)
	decode(t, browser.call("GET", "/api/activity/timeline"+window, "", "", 200), &compacted)
	if len(compacted.Items) != 3 || compacted.Items[1].Time.TotalMillis != 5000 || compacted.Items[2].Time.TotalMillis != 5000 {
		t.Fatalf("compacted Activity after partial purge = %+v", compacted)
	}
	for index, title := range []string{"Article one", "Article two"} {
		var chunkID string
		if err := pool.QueryRow(t.Context(), "select gen_random_uuid()::text").Scan(&chunkID); err != nil {
			t.Fatal(err)
		}
		payload = fmt.Sprintf(`{"events":[{"id":"%s","kind":"USAGE","targetType":"DOMAIN",
			"target":"example.com","application":"macos.bundle.id.com.google.chrome","pageTitle":"%s",
			"startedAt":"2026-12-03T12:00:%d0Z","endedAt":"2026-12-03T12:00:%d0Z"}]}`, chunkID, title, index, index+1)
		if receipt := upload(device+"/events", 200); receipt.Stored != 1 {
			t.Fatalf("page title checkpoint = %+v", receipt)
		}
	}
	decode(t, browser.call("GET", "/api/activity/timeline?from=2026-12-03T12:00:00Z&to=2026-12-03T12:30:00Z", "", "", 200), &sites)
	if len(sites.Items) != 2 || sites.Items[0].PageTitle != "Article two" || sites.Items[1].PageTitle != "Article one" {
		t.Fatalf("distinct titles in Activity = %+v", sites)
	}
	const preview = "macos.bundle.id.com.apple.preview"
	for index, title := range []string{"First.pdf", "Second.pdf"} {
		var chunkID string
		if err := pool.QueryRow(t.Context(), "select gen_random_uuid()::text").Scan(&chunkID); err != nil {
			t.Fatal(err)
		}
		payload = fmt.Sprintf(`{"events":[{"id":"%s","kind":"USAGE","targetType":"APP","target":"%s",
			"appName":"Preview","pageTitle":"%s","startedAt":"2026-12-03T12:30:%d0Z","endedAt":"2026-12-03T12:30:%d0Z"}]}`,
			chunkID, preview, title, index, index+1)
		if receipt := upload(device+"/events", 200); receipt.Stored != 1 {
			t.Fatalf("window title checkpoint = %+v", receipt)
		}
	}
	decode(t, browser.call("GET", "/api/activity/timeline?from=2026-12-03T12:30:00Z&to=2026-12-03T13:00:00Z", "", "", 200), &sites)
	if len(sites.Items) != 2 || sites.Items[0].AppName != "Preview" ||
		sites.Items[0].PageTitle != "Second.pdf" || sites.Items[1].PageTitle != "First.pdf" {
		t.Fatalf("distinct Preview titles in Activity = %+v", sites)
	}
	var latestReport struct {
		Targets []struct{ Key, PageTitle string }
	}
	decode(t, browser.call("GET", "/api/activity/report?from=2026-12-03&to=2026-12-03&timezone=UTC", "", "", 200), &latestReport)
	if !slices.ContainsFunc(latestReport.Targets, func(target struct{ Key, PageTitle string }) bool {
		return target.Key == "example.com" && target.PageTitle == "Article two"
	}) {
		t.Fatalf("latest page title in Activity report = %+v", latestReport)
	}
	if !slices.ContainsFunc(latestReport.Targets, func(target struct{ Key, PageTitle string }) bool {
		return target.Key == preview && target.PageTitle == "Second.pdf"
	}) {
		t.Fatalf("latest Preview title in Activity report = %+v", latestReport)
	}
	checkAgentRequest("DELETE", agents+"/"+eventID+"/connection", http.StatusUnauthorized)
	checkAgentRequest("DELETE", device+"/connection", http.StatusNoContent)
	checkAgentRequest("GET", device+"/connection", http.StatusUnauthorized)
	upload(device+"/events", 401)
}

func checkActivity(t *testing.T, client *browser, id string) {
	t.Helper()
	device := "/api/activity/devices/" + id
	client.call("PUT", device, `{"name":"Phone","platform":"ANDROID","syncEnabled":true}`, "application/json", 200)
	body := `{"events":[{"id":"` + id + `","kind":"USAGE","targetType":"APP","target":"org.dayora.test","startedAt":"2026-12-02T10:00:00Z","endedAt":"2026-12-02T10:10:00Z"}]}`
	var ingest struct{ Stored, Duplicates, Ignored int }
	client.call("POST", "/api/activity/exclusions", `{"targetType":"APP","target":"org.dayora.test"}`, "application/json", 200)
	var recordingPolicy struct {
		Exclusions []struct{ TargetType, Target string }
	}
	decode(t, client.call("GET", device+"/policy", "", "", 200), &recordingPolicy)
	if len(recordingPolicy.Exclusions) != 1 || recordingPolicy.Exclusions[0].Target != "org.dayora.test" {
		t.Fatalf("Android recording exclusions = %+v", recordingPolicy)
	}
	decode(t, client.call("POST", device+"/events", body, "application/json", 200), &ingest)
	if ingest.Ignored != 1 || ingest.Stored != 0 {
		t.Fatalf("excluded activity = %+v", ingest)
	}
	client.call("DELETE", "/api/activity/exclusions?targetType=APP&target=org.dayora.test", "", "", 204)
	decode(t, client.call("POST", device+"/events", body, "application/json", 200), &ingest)
	if ingest.Stored != 1 {
		t.Fatalf("stored activity = %+v", ingest)
	}
	decode(t, client.call("POST", device+"/events", body, "application/json", 200), &ingest)
	if ingest.Duplicates != 1 {
		t.Fatalf("duplicate activity = %+v", ingest)
	}
	client.call("POST", device+"/events", strings.Replace(body, "10:10:00", "10:11:00", 1), "application/json", 409)
	window := "?from=2026-12-02T09:00:00Z&to=2026-12-02T11:00:00Z"
	var timeline struct {
		Items []struct {
			Target string
			Time   struct{ TotalMillis int64 }
		}
	}
	decode(t, client.call("GET", "/api/activity/timeline"+window, "", "", 200), &timeline)
	if len(timeline.Items) != 1 || timeline.Items[0].Time.TotalMillis != 600000 {
		t.Fatalf("timeline = %+v", timeline)
	}
	client.call("GET", "/api/activity/contexts"+window, "", "", 200)
	var report struct{ Total struct{ TotalMillis int64 } }
	decode(t, client.call("GET", "/api/activity/report?from=2026-12-02&to=2026-12-02&timezone=UTC", "", "", 200), &report)
	if report.Total.TotalMillis != 600000 {
		t.Fatalf("report = %+v", report)
	}
	var coverage struct {
		DayMillis, ScreenMillis, TimerMillis, ManualMillis, UnknownMillis, RemainingMillis int64
		Gaps                                                                               []struct{ From, To time.Time }
	}
	decode(t, client.call("GET", "/api/activity/coverage?date=2026-12-02&timezone=UTC", "", "", 200), &coverage)
	if coverage.DayMillis != 86400000 || coverage.ScreenMillis != 600000 || coverage.RemainingMillis != 0 ||
		coverage.UnknownMillis != 85800000 || len(coverage.Gaps) != 2 {
		t.Fatalf("activity coverage = %+v", coverage)
	}
	var analyticsDays []struct{ UsageMillis int64 }
	decode(t, client.call("GET", "/api/analytics/daily?from=2026-12-02&to=2026-12-03&timezone=UTC", "", "", 200), &analyticsDays)
	if len(analyticsDays) != 2 || analyticsDays[0].UsageMillis != report.Total.TotalMillis || analyticsDays[1].UsageMillis != 0 {
		t.Fatalf("daily app usage = %+v", analyticsDays)
	}
	client.call("GET", device+"/icons/missing", "", "", 200)
	client.call("PUT", device+"/daily-limits/org.dayora.test", `{"limitSeconds":60,"timezone":"Asia/Makassar"}`, "application/json", 204)
	client.call("POST", "/api/activity/rules", `{"targetType":"APP","target":"org.dayora.test","mode":"SCHEDULE","enabled":true,"schedule":{"timezone":"UTC","startsAt":"22:00","endsAt":"03:00","weekdays":[1,2,3]}}`, "application/json", 201)
	var policy struct {
		Rules      []struct{ RequiresLocalUsage bool }
		Exclusions []json.RawMessage
	}
	decode(t, client.call("GET", device+"/policy", "", "", 200), &policy)
	if len(policy.Rules) != 2 || policy.Exclusions == nil || len(policy.Exclusions) != 0 {
		t.Fatalf("policy = %+v", policy)
	}
	client.call("DELETE", "/api/activity/history"+window, "", "", 200)
	decode(t, client.call("POST", device+"/events", body, "application/json", 200), &ingest)
	if ingest.Ignored != 1 {
		t.Fatalf("purged replay = %+v", ingest)
	}

	watchID := "11111111-1111-4111-8111-111111111111"
	watchDevice := "/api/activity/devices/" + watchID
	client.call("PUT", watchDevice, `{"name":"Pixel Watch","platform":"WEAR_OS","syncEnabled":true}`, "application/json", 200)
	wearEvents := `{"events":[` +
		`{"id":"22222222-2222-4222-8222-222222222222","kind":"USAGE","targetType":"ACTIVITY","target":"sleep","appName":"Sleep","category":"REST","startedAt":"2026-12-04T00:00:00Z","endedAt":"2026-12-04T07:00:00Z"},` +
		`{"id":"33333333-3333-4333-8333-333333333333","kind":"USAGE","targetType":"ACTIVITY","target":"running","appName":"Running","category":"EXERCISE","startedAt":"2026-12-04T07:30:00Z","endedAt":"2026-12-04T08:00:00Z"}` +
		`]}`
	decode(t, client.call("POST", watchDevice+"/events", wearEvents, "application/json", 200), &ingest)
	if ingest.Stored != 2 {
		t.Fatalf("wear activity ingest = %+v", ingest)
	}
	client.call("POST", "/api/activity/rules", `{"targetType":"ACTIVITY","target":"sleep","mode":"BLOCK_NOW","enabled":true}`, "application/json", 400)
	var wearReport struct {
		Targets    []struct{ Type, Key, Label string }
		Categories []struct {
			Key  string
			Time struct{ TotalMillis int64 }
		}
	}
	decode(t, client.call("GET", "/api/activity/report?from=2026-12-04&to=2026-12-04&timezone=UTC&deviceId="+watchID, "", "", 200), &wearReport)
	if !slices.ContainsFunc(wearReport.Targets, func(target struct{ Type, Key, Label string }) bool {
		return target.Type == "ACTIVITY" && target.Key == "running" && target.Label == "Running"
	}) || !slices.ContainsFunc(wearReport.Categories, func(cat struct {
		Key  string
		Time struct{ TotalMillis int64 }
	}) bool {
		return cat.Key == "EXERCISE" && cat.Time.TotalMillis == 1800000
	}) {
		t.Fatalf("wear activity report = %+v", wearReport)
	}
}

func checkAdmin(t *testing.T, regular *browser, pool *pgxpool.Pool, base, suffix string) {
	t.Helper()
	adminName := "go-admin-" + suffix
	const password = "initial admin password"
	const changed = "changed account password"
	const userPassword = "initial user password"
	if err := identity.BootstrapAdmin(t.Context(), pool, adminName, password, "UTC"); err != nil {
		t.Fatal(err)
	}
	regular.call("POST", "/api/admin/users", "{}", "application/json", 403)
	admin, member := newBrowser(t, base), newBrowser(t, base)
	login := func(b *browser, username, password string, code int) {
		b.refreshCSRF()
		b.call("POST", "/api/auth/login", url.Values{"username": {username}, "password": {password}}.Encode(), "application/x-www-form-urlencoded", code)
		if code == 204 {
			b.refreshCSRF()
		}
	}
	login(admin, adminName, password, 204)
	memberName := "go-member-" + suffix
	var created struct {
		ID, Role string
		Enabled  bool
	}
	decode(t, admin.call("POST", "/api/admin/users", `{"username":"`+memberName+`","password":"`+userPassword+`","timezone":"UTC"}`, "application/json", 201), &created)
	if created.Role != "USER" || !created.Enabled {
		t.Fatalf("created account = %+v", created)
	}
	login(member, memberName, userPassword, 204)
	path := "/api/admin/users/" + created.ID
	admin.call("POST", path+"/disable", "", "", 200)
	member.call("GET", "/api/auth/me", "", "", 401)
	admin.call("POST", path+"/enable", "", "", 200)
	login(member, memberName, userPassword, 204)
	admin.call("PUT", path+"/password", `{"password":"`+changed+`"}`, "application/json", 204)
	member.call("GET", "/api/auth/me", "", "", 401)
	login(member, memberName, changed, 204)
}

func checkPlanningAndPush(t *testing.T, client *browser, db *pgxpool.Pool, owner, workspace, device string) {
	t.Helper()
	newID := func() string {
		t.Helper()
		var id string
		if err := db.QueryRow(t.Context(), "select gen_random_uuid()::text").Scan(&id); err != nil {
			t.Fatal(err)
		}
		return id
	}
	type record struct {
		ID              string
		Revision        int64
		BodyFormat      string
		Kind            string
		Status          string
		ProjectID       string
		DurationSeconds int64
	}
	taskID := newID()
	client.callWithKey("POST", "/api/tasks", `{"title":"Queued task","dueDate":"2026-12-21","workspaceId":"`+workspace+`"}`, "application/json", taskID, 201)
	client.callWithKey("POST", "/api/tasks", `{"title":"Queued task","dueDate":"2026-12-21","workspaceId":"`+workspace+`"}`, "application/json", taskID, 201)
	client.callWithKey("POST", "/api/tasks", `{"title":"Different","workspaceId":"`+workspace+`"}`, "application/json", taskID, 409)
	var tasks struct {
		Content       []record
		TotalElements int64
	}
	decode(t, client.call("GET", "/api/tasks?workspaceId="+workspace, "", "", 200), &tasks)
	if tasks.TotalElements != 1 || len(tasks.Content) != 1 || tasks.Content[0].ID != taskID || tasks.Content[0].Status != "TODO" {
		t.Fatalf("task page = %+v", tasks)
	}
	labelsPath := "/api/workspaces/" + workspace + "/labels"
	var label record
	decode(t, client.call("POST", labelsPath, `{"name":"Planning","color":"#123456"}`, "application/json", 201), &label)
	var labels []record
	decode(t, client.call("PUT", "/api/tasks/"+taskID+"/labels", `{"labelIds":["`+label.ID+`","`+label.ID+`"]}`, "application/json", 200), &labels)
	if len(labels) != 1 || labels[0].ID != label.ID {
		t.Fatalf("assigned labels = %+v", labels)
	}
	client.call("PUT", "/api/tasks/"+taskID+"/labels", `{"labelIds":["`+newID()+`"]}`, "application/json", 400)
	decode(t, client.call("GET", "/api/tasks/"+taskID+"/labels", "", "", 200), &labels)
	if len(labels) != 1 || labels[0].ID != label.ID {
		t.Fatalf("invalid assignment changed existing labels: %+v", labels)
	}
	statusPath := "/api/workspaces/" + workspace + "/task-statuses"
	var initialStatuses []struct {
		ID, Category string
		IsDefault    bool
	}
	decode(t, client.call("GET", statusPath, "", "", 200), &initialStatuses)
	if len(initialStatuses) != 4 {
		t.Fatalf("default task columns = %+v", initialStatuses)
	}
	var custom record
	decode(t, client.call("POST", statusPath, `{"name":"Doing","category":"STARTED","color":"#123456"}`, "application/json", 201), &custom)
	var taskRecord record
	decode(t, client.call("PUT", "/api/tasks/"+taskID+"?baseRevision=1", `{"title":"Queued task","statusId":"`+custom.ID+`"}`, "application/json", 200), &taskRecord)
	if taskRecord.Status != "IN_PROGRESS" {
		t.Fatalf("custom status projection = %+v", taskRecord)
	}
	client.call("POST", statusPath+"/"+custom.ID+"/archive", "{}", "application/json", 400)
	var replacement string
	for _, status := range initialStatuses {
		if status.Category == "COMPLETED" {
			replacement = status.ID
		}
	}
	client.call("POST", statusPath+"/"+custom.ID+"/archive", `{"replacementStatusId":"`+replacement+`"}`, "application/json", 200)
	decode(t, client.call("GET", "/api/tasks/"+taskID, "", "", 200), &taskRecord)
	if taskRecord.Status != "DONE" || taskRecord.Revision != 3 {
		t.Fatalf("replacement task status = %+v", taskRecord)
	}

	var note record
	decode(t, client.call("POST", "/api/notes", `{"title":"Needle","body":"Markdown","bodyFormat":"MARKDOWN","workspaceId":"`+workspace+`"}`, "application/json", 201), &note)
	decode(t, client.call("PUT", "/api/notes/"+note.ID+"?baseRevision=1", `{"title":"Needle","body":"Search target"}`, "application/json", 200), &note)
	if note.BodyFormat != "MARKDOWN" || note.Revision != 2 {
		t.Fatalf("updated note = %+v", note)
	}
	var notes []record
	decode(t, client.call("GET", "/api/notes?q=needle+target&workspaceId="+workspace, "", "", 200), &notes)
	if len(notes) != 1 || notes[0].ID != note.ID {
		t.Fatalf("note search = %+v", notes)
	}

	var project record
	decode(t, client.call("POST", "/api/workspaces/"+workspace+"/projects", `{"name":"Focus block"}`, "application/json", 201), &project)
	eventFields := `"title":"Focus block","startsAt":"2026-12-04T15:50:00Z","endsAt":"2026-12-04T16:10:00Z","timezone":"Asia/Makassar","workspaceId":"` + workspace + `"`
	var event record
	decode(t, client.call("POST", "/api/calendar", "{"+eventFields+`,"kind":"TIME_BLOCK","projectId":"`+project.ID+`"}`, "application/json", 201), &event)
	decode(t, client.call("PUT", "/api/calendar/"+event.ID+"?baseRevision=1", "{"+eventFields+"}", "application/json", 200), &event)
	if event.Kind != "TIME_BLOCK" || event.ProjectID != project.ID || event.Revision != 2 {
		t.Fatalf("updated calendar = %+v", event)
	}

	var entry record
	decode(t, client.call("POST", "/api/time-entries", `{"workspaceId":"`+workspace+`","taskId":"`+taskID+`","startedAt":"2026-12-04T15:50:00.900001Z","endedAt":"2026-12-04T15:50:03.500001Z"}`, "application/json", 201), &entry)
	if entry.DurationSeconds != 2 {
		t.Fatalf("duration = %+v", entry)
	}
	client.call("DELETE", "/api/time-entries/"+entry.ID+"?baseRevision=0", "", "", 409)
	client.call("DELETE", "/api/time-entries/"+entry.ID+"?baseRevision=1", "", "", 204)

	op := func(opID, kind, id, action string, revision int, payload string) string {
		return `{"operationId":"` + opID + `","entityType":"` + kind + `","entityId":"` + id + `","baseRevision":` + strconv.Itoa(revision) + `,"action":"` + action + `","payload":` + payload + "}"
	}
	push := func(operations string, code int) []byte {
		return client.call("POST", "/api/sync/push", `{"deviceId":"`+device+`","operations":[`+operations+`]}`, "application/json", code)
	}
	offlineID, operationID := newID(), newID()
	create := op(operationID, "TASK", offlineID, "UPSERT", 0, `{"title":"Offline","workspaceId":"`+workspace+`","projectId":"`+project.ID+`"}`)
	conflict := op(newID(), "TASK", taskID, "DELETE", 9, "{}")
	push(create+","+conflict, 409)
	client.call("GET", "/api/tasks/"+offlineID, "", "", 404)
	var receiptCount int
	if err := db.QueryRow(t.Context(), "select count(*) from sync_receipt where owner_id=$1 and operation_id=$2", owner, operationID).Scan(&receiptCount); err != nil || receiptCount != 0 {
		t.Fatalf("failed batch wrote receipt: count=%d err=%v", receiptCount, err)
	}
	first := push(create, 200)
	if retry := push(create, 200); string(first) != string(retry) {
		t.Fatalf("retry changed receipt: before=%s retry=%s", first, retry)
	}
	push(strings.Replace(create, "Offline", "Changed", 1), 409)
	client.call("GET", "/api/tasks/"+offlineID, "", "", 200)

	type focusRecord struct {
		ID, State, Phase string
		EpochMillis      int64
	}
	listener, err := db.Acquire(t.Context())
	if err != nil {
		t.Fatal(err)
	}
	defer func() {
		_, _ = listener.Exec(t.Context(), "UNLISTEN dayora_focus_push")
		listener.Release()
	}()
	if _, err := listener.Exec(t.Context(), "LISTEN dayora_focus_push"); err != nil {
		t.Fatal(err)
	}

	var focusItem focusRecord
	focusInput := `{"workspaceId":"` + workspace + `","taskId":"` + taskID + `","durationSeconds":120}`
	decode(t, client.call("POST", "/api/focus", focusInput, "application/json", 201), &focusItem)
	if focusItem.State != "RUNNING" || focusItem.EpochMillis == 0 {
		t.Fatalf("focus start response = %+v", focusItem)
	}
	wakeCtx, cancelWake := context.WithTimeout(t.Context(), time.Second)
	wake, err := listener.Conn().WaitForNotification(wakeCtx)
	cancelWake()
	if err != nil || wake.Channel != "dayora_focus_push" {
		t.Fatalf("focus commit did not wake push worker: %v, %v", wake, err)
	}
	client.call("POST", "/api/focus", focusInput, "application/json", 409)
	focusPath := "/api/focus/" + focusItem.ID
	decode(t, client.call("POST", focusPath+"/pause", "{}", "application/json", 200), &focusItem)
	if focusItem.State != "PAUSED" {
		t.Fatalf("paused Focus = %+v", focusItem)
	}
	client.call("POST", focusPath+"/resume", "{}", "application/json", 200)
	client.call("POST", focusPath+"/complete", "{}", "application/json", 200)
	client.call("POST", focusPath+"/complete", "{}", "application/json", 200)
	client.call("GET", "/api/focus/current", "", "", 204)
	var entries int
	if err := db.QueryRow(t.Context(), "select count(*) from time_entry where focus_session_id=$1", focusItem.ID).Scan(&entries); err != nil || entries != 1 {
		t.Fatalf("Focus time entries = %d, error = %v", entries, err)
	}
	decode(t, client.call("POST", "/api/focus", `{"workspaceId":"`+workspace+`","mode":"POMODORO","focusDurationMinutes":1,"cyclesBeforeLongBreak":1}`, "application/json", 201), &focusItem)
	execSQL(t, db, t.Context(), "update focus_session set running_since=now()-interval '61 seconds',started_at=now()-interval '61 seconds' where id=$1", focusItem.ID)
	decode(t, client.call("GET", "/api/focus/current", "", "", 200), &focusItem)
	if focusItem.Phase != "LONG_BREAK" {
		t.Fatalf("advanced Pomodoro = %+v", focusItem)
	}
	var habit record
	decode(t, client.call("POST", "/api/habits", `{"name":"Consistency","frequency":"DAILY","dailyTargetMinutes":20}`, "application/json", 201), &habit)
	habitPath := "/api/habits/" + habit.ID
	client.call("POST", habitPath+"/logs/2026-12-02", "{}", "application/json", 200)
	client.call("POST", habitPath+"/logs/2026-12-03", "{}", "application/json", 200)
	var streak struct{ Current int }
	decode(t, client.call("GET", habitPath+"/streak?date=2026-12-03", "", "", 200), &streak)
	if streak.Current != 2 {
		t.Fatalf("streak = %+v", streak)
	}
	client.call("GET", habitPath+"/logs?from=2026-12-01&to=2026-12-07", "", "", 200)
	client.call("GET", "/api/habits/daily-progress?date=2026-12-03", "", "", 200)
	client.call("PUT", habitPath+"/goal", `{"targetCount":3}`, "application/json", 200)
	client.call("DELETE", habitPath+"/goal", "", "", 204)
	client.call("PUT", habitPath+"/reminder", `{"localTime":"19:00"}`, "application/json", 200)
	client.call("GET", habitPath+"/reminder", "", "", 200)
	client.call("DELETE", habitPath+"/reminder", "", "", 204)

	counterInput := `{"habitId":"` + habit.ID + `"}`
	var counter struct {
		ID                 string
		Counted, CheckedIn bool
	}
	decode(t, client.call("POST", "/api/habit-counter", counterInput, "application/json", 200), &counter)
	var retryCounter struct{ ID string }
	decode(t, client.call("POST", "/api/habit-counter", counterInput, "application/json", 200), &retryCounter)
	if retryCounter.ID != counter.ID {
		t.Fatalf("repeat start created another counter: %+v", retryCounter)
	}
	decode(t, client.call("GET", "/api/focus/current", "", "", 200), &focusItem)
	if focusItem.State != "PAUSED" {
		t.Fatalf("habit counter did not pause focus: %+v", focusItem)
	}
	client.call("POST", "/api/focus/"+focusItem.ID+"/resume", "{}", "application/json", 409)
	execSQL(t, db, t.Context(), "update habit_timer set started_at=now()-interval '4 minutes' where id=$1", counter.ID)
	decode(t, client.call("POST", "/api/habit-counter/"+counter.ID+"/finish", "{}", "application/json", 200), &counter)
	if !counter.CheckedIn || !counter.Counted {
		t.Fatalf("finished counter = %+v", counter)
	}
	client.call("POST", "/api/focus/"+focusItem.ID+"/cancel", "{}", "application/json", 200)
	now := time.Now().UTC().Truncate(time.Second)
	sleep := `{"startedAt":"` + now.Add(-9*time.Hour).Format(time.RFC3339) + `","endedAt":"` + now.Add(-2*time.Hour).Format(time.RFC3339) + `"}`
	client.call("POST", "/api/habit-counter/detected-sleep", sleep, "application/json", 204)
	client.call("POST", "/api/habit-counter/detected-sleep", sleep, "application/json", 204)
	var sleepRows int
	if err := db.QueryRow(t.Context(), "select count(*) from habit_timer where owner_id=$1 and source='ANDROID_SLEEP_ESTIMATE'", owner).Scan(&sleepRows); err != nil || sleepRows != 1 {
		t.Fatalf("detected sleep rows = %d, error = %v", sleepRows, err)
	}

	const watch = "integration-watch"
	command := `{"operationId":"` + newID() + `","deviceId":"` + watch + `","action":"start","mode":"NORMAL"}`
	client.call("POST", "/api/wear/commands", command, "application/json", 403)
	var pairing struct{ Token string }
	decode(t, client.call("POST", "/api/wear/pairing", `{"deviceId":"`+watch+`"}`, "application/json", 200), &pairing)
	claim := `{"deviceId":"` + watch + `","token":"` + pairing.Token + `"}`
	client.call("POST", "/api/wear/pairing/consume", claim, "application/json", 200)
	client.call("POST", "/api/wear/pairing/consume", claim, "application/json", 409)
	started := client.call("POST", "/api/wear/commands", command, "application/json", 200)
	if retry := client.call("POST", "/api/wear/commands", command, "application/json", 200); string(started) != string(retry) {
		t.Fatalf("Wear command retry changed response")
	}
	client.call("POST", "/api/wear/commands", strings.Replace(command, "NORMAL", "POMODORO", 1), "application/json", 409)
	client.call("GET", "/api/wear/state?timezone=Asia%2FMakassar", "", "", 200)
	client.call("DELETE", "/api/wear/devices/"+watch, "", "", 204)
	client.call("POST", "/api/wear/commands", command, "application/json", 403)
}

type browser struct {
	t             *testing.T
	url           string
	client        *http.Client
	header, token string
}

func newBrowser(t *testing.T, base string) *browser {
	t.Helper()
	jar, err := cookiejar.New(nil)
	if err != nil {
		t.Fatal(err)
	}
	return &browser{t: t, url: base, client: &http.Client{Jar: jar}}
}

func (b *browser) refreshCSRF() {
	b.t.Helper()
	var csrf struct{ HeaderName, Token string }
	decode(b.t, b.call("GET", "/api/auth/csrf", "", "", 200), &csrf)
	b.header, b.token = csrf.HeaderName, csrf.Token
}

func (b *browser) call(method, path, body, contentType string, status int) []byte {
	return b.callWithKey(method, path, body, contentType, "", status)
}

func (b *browser) callWithKey(method, path, body, contentType, key string, status int) []byte {
	b.t.Helper()
	r, err := http.NewRequestWithContext(b.t.Context(), method, b.url+path, strings.NewReader(body))
	if err != nil {
		b.t.Fatal(err)
	}
	if b.header != "" {
		r.Header.Set(b.header, b.token)
	}
	if contentType != "" {
		r.Header.Set("Content-Type", contentType)
	}
	if key != "" {
		r.Header.Set("Idempotency-Key", key)
	}
	resp, err := b.client.Do(r)
	if err != nil {
		b.t.Fatal(err)
	}
	defer resp.Body.Close()
	data, err := io.ReadAll(resp.Body)
	if err != nil || resp.StatusCode != status {
		b.t.Fatalf("%s %s: wanted %d, got %d, %v, body: %s", method, path, status, resp.StatusCode, err, data)
	}
	return data
}

func decode(t *testing.T, data []byte, dest any) {
	t.Helper()
	if err := json.Unmarshal(data, dest); err != nil {
		t.Fatalf("decode %s: %v", data, err)
	}
}

func execSQL(t *testing.T, pool *pgxpool.Pool, ctx context.Context, sql string, args ...any) {
	t.Helper()
	if _, err := pool.Exec(ctx, sql, args...); err != nil {
		t.Fatal(err)
	}
}
