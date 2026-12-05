package push

import (
	"encoding/json"
	"io"
	"net/http"
	"strings"
	"testing"
)

type testTransport func(*http.Request) (*http.Response, error)

func (f testTransport) RoundTrip(r *http.Request) (*http.Response, error) { return f(r) }

func TestFirebaseMessageContract(t *testing.T) {
	for _, tc := range []struct{ kind, platform, wantConfig string }{
		{"pomodoro_phase_changed", "ANDROID", "android"},
		{"pomodoro_phase_changed", "ANDROID_FLUTTER", "android"},
		{"focus_invalidated", "ANDROID_FLUTTER", "android"},
		{"sync_invalidated", "WEB", "webpush"},
		{"habit_reminder", "WEB", "notification"},
		{"habit_goal_reached", "ANDROID", "android"},
		{"session_revoked", "ANDROID", "webpush"},
		{"session_revoked", "IOS", "apns"},
		{"habit_reminder", "IOS", "apns"},
		{"habit_reminder", "ANDROID_FLUTTER", "notification"},
	} {
		t.Run(tc.kind, func(t *testing.T) {
			s := Service{project: "dayora-test", client: &http.Client{Transport: testTransport(func(req *http.Request) (*http.Response, error) {
				if req.Method != http.MethodPost || req.URL.Host != "fcm.googleapis.com" || req.URL.Path != "/v1/projects/dayora-test/messages:send" {
					t.Fatalf("wrong request: %s %s", req.Method, req.URL)
				}
				var out struct{ Message map[string]json.RawMessage }
				if err := json.NewDecoder(req.Body).Decode(&out); err != nil {
					t.Fatal(err)
				}
				if out.Message[tc.wantConfig] == nil || !strings.Contains(string(out.Message["data"]), tc.kind) {
					t.Fatalf("message = %s", out.Message)
				}
				if tc.platform == "ANDROID_FLUTTER" && (tc.kind == "focus_invalidated" || tc.kind == "pomodoro_phase_changed") {
					var config map[string]string
					if err := json.Unmarshal(out.Message["android"], &config); err != nil {
						t.Fatal(err)
					}
					if config["priority"] != "HIGH" || out.Message["notification"] != nil {
						t.Fatalf("timer sync must be high-priority data only: %s", out.Message)
					}
				}
				return &http.Response{StatusCode: http.StatusOK, Body: io.NopCloser(strings.NewReader(`{"name":"test"}`))}, nil
			})}}
			if err := s.send(t.Context(), target{Token: "fixture", Platform: tc.platform}, map[string]string{"type": tc.kind, "title": "Dayora", "body": "Reminder"}); err != nil {
				t.Fatal(err)
			}
		})
	}
}
