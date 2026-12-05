package main

import (
	"context"
	"encoding/json"
	"io"
	"net/http"
	"net/http/cookiejar"
	"net/http/httptest"
	"net/url"
	"os"
	"strconv"
	"strings"
	"testing"
	"time"

	"dayora.app/backend/internal/identity"
	"dayora.app/backend/migrations"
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
	execSQL(t, pool, ctx, `insert into time_entry(id, owner_id, workspace_id, source, duration_seconds, started_at, ended_at)
		values (gen_random_uuid(), $1, $2, 'MANUAL', 1800, '2026-12-02T15:45:00Z', '2026-12-02T16:15:00Z')`, account.ID, workspace)
	execSQL(t, pool, ctx, `insert into habit_log(habit_id, owner_id, completed_date)
		select id, owner_id, '2026-12-03' from habit where owner_id=$1 and preset_key='SLEEP'`, account.ID)

	query := "?from=2026-12-02&to=2026-12-04&timezone=Asia%2FMakassar&workspaceId=" + workspace
	var summary struct{ ManualSeconds, CompletedHabits int64 }
	decode(t, first.call("GET", "/api/analytics/summary"+query, "", "", 200), &summary)
	if summary.ManualSeconds != 1800 || summary.CompletedHabits != 1 {
		t.Fatalf("summary = %+v", summary)
	}
	var days []struct {
		Date                           string
		ManualSeconds, CompletedHabits int64
	}
	decode(t, first.call("GET", "/api/analytics/daily"+query, "", "", 200), &days)
	if len(days) != 3 || days[0].Date != "2026-12-02" || days[0].ManualSeconds != 900 ||
		days[1].ManualSeconds != 900 || days[1].CompletedHabits != 1 || days[2].ManualSeconds != 0 {
		t.Fatalf("daily = %+v", days)
	}
	first.call("GET", "/api/analytics/daily?from=2026-01-01&to=2027-01-02", "", "", 400)
	first.call("GET", "/api/analytics/summary?from=2026-12-02&to=2026-12-04&workspaceId="+testID, "", "", 400)
	checkPlanningAndPush(t, first, pool, account.ID, workspace, testID)
	checkActivity(t, first, testID)
	checkAdmin(t, first, pool, server.URL, testID)
	first.call("POST", "/api/auth/logout", "", "", 204)
	first.call("GET", "/api/auth/me", "", "", 401)
}

func checkActivity(t *testing.T, client *browser, id string) {
	t.Helper()
	device := "/api/activity/devices/" + id
	client.call("PUT", device, `{"name":"Phone","platform":"ANDROID","syncEnabled":true}`, "application/json", 200)
	body := `{"events":[{"id":"` + id + `","kind":"USAGE","targetType":"APP","target":"org.dayora.test","startedAt":"2026-12-02T10:00:00Z","endedAt":"2026-12-02T10:10:00Z"}]}`
	var ingest struct{ Stored, Duplicates, Ignored int }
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
	client.call("GET", device+"/icons/missing", "", "", 200)
	client.call("PUT", device+"/daily-limits/org.dayora.test", `{"limitSeconds":60,"timezone":"Asia/Makassar"}`, "application/json", 204)
	client.call("POST", "/api/activity/rules", `{"targetType":"APP","target":"org.dayora.test","mode":"SCHEDULE","enabled":true,"schedule":{"timezone":"UTC","startsAt":"22:00","endsAt":"03:00","weekdays":[1,2,3]}}`, "application/json", 201)
	var policy struct {
		Rules []struct{ RequiresLocalUsage bool }
	}
	decode(t, client.call("GET", device+"/policy", "", "", 200), &policy)
	if len(policy.Rules) != 2 {
		t.Fatalf("policy = %+v", policy)
	}
	client.call("DELETE", "/api/activity/history"+window, "", "", 200)
	decode(t, client.call("POST", device+"/events", body, "application/json", 200), &ingest)
	if ingest.Ignored != 1 {
		t.Fatalf("purged replay = %+v", ingest)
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
