package activity

import (
	"context"
	"io"
	"net/http"
	"net/netip"
	"net/url"
	"strings"
	"testing"
)

type iconTestTransport func(*http.Request) (*http.Response, error)

func (transport iconTestTransport) RoundTrip(request *http.Request) (*http.Response, error) {
	return transport(request)
}

func TestFaviconFetchUsesTheDeclaredIconWhenTheDefaultIsMissing(t *testing.T) {
	previous := siteIconClient
	t.Cleanup(func() { siteIconClient = previous })
	siteIconClient = &http.Client{Transport: iconTestTransport(func(request *http.Request) (*http.Response, error) {
		code, body := http.StatusOK, ""
		switch request.URL.Path {
		case "/favicon.ico":
			code = http.StatusNotFound
		case "/":
			body = `<link rel="icon" href="/assets/favicon.png">` + strings.Repeat("x", siteIconLimit)
		case "/assets/favicon.png":
			body = "\x89PNG\r\n\x1a\n"
		default:
			t.Errorf("unexpected favicon request %s", request.URL.Path)
		}
		return &http.Response{StatusCode: code, Body: io.NopCloser(strings.NewReader(body))}, nil
	})}
	data, kind := fetchSiteIcon(context.Background(), "example.com")
	if len(data) != 8 || kind == nil || *kind != "image/png" {
		t.Fatalf("favicon = %d bytes, type %v", len(data), kind)
	}
}

func TestDeclaredIconStaysOnTheRecordedWebsite(t *testing.T) {
	home := url.URL{Scheme: "https", Host: "example.com", Path: "/"}
	page := []byte(`<link rel="icon" href="https://other.example/icon.png">
		<link rel="shortcut icon" href="/static/site.png">`)
	if got := declaredSiteIcon(home, page); got == nil || got.String() != "https://example.com/static/site.png" {
		t.Fatalf("declared favicon = %v", got)
	}
	if got := declaredSiteIcon(home, []byte(`<link rel="icon" href="http://example.com/icon.png">`)); got != nil {
		t.Fatalf("accepted insecure favicon = %v", got)
	}
}

func TestFaviconDialOnlyAcceptsPublicAddresses(t *testing.T) {
	for _, address := range []string{"127.0.0.1", "169.254.169.254", "10.0.0.1", "100.64.1.1", "::ffff:127.0.0.1", "fc00::1", "64:ff9b::7f00:1", "2002:7f00:1::1"} {
		if publicIconIP(netip.MustParseAddr(address)) {
			t.Errorf("accepted non-public address %s", address)
		}
	}
	for _, address := range []string{"8.8.8.8", "2606:4700:4700::1111"} {
		if !publicIconIP(netip.MustParseAddr(address)) {
			t.Errorf("rejected public address %s", address)
		}
	}
}
