package activity

import (
	"bytes"
	"context"
	"errors"
	"io"
	"net"
	"net/http"
	"net/netip"
	"net/url"
	"strings"
	"time"

	"dev.agussuhardi.dayora/internal/identity"
	"github.com/jackc/pgx/v5"
	"golang.org/x/net/html"
)

const siteIconLimit = 64 << 10
const missingIconRetry = 15 * time.Minute

const visibleSite = `exists(select 1 from activity_event e
	where e.owner_id=$1 and e.target_type='DOMAIN' and e.target=$2 and e.kind='USAGE'
	and not ` + ExcludedEventSQL + `)`

var blockedIconNetworks = []netip.Prefix{
	netip.MustParsePrefix("0.0.0.0/8"), netip.MustParsePrefix("100.64.0.0/10"),
	netip.MustParsePrefix("192.0.0.0/24"), netip.MustParsePrefix("192.0.2.0/24"),
	netip.MustParsePrefix("192.88.99.0/24"), netip.MustParsePrefix("198.18.0.0/15"),
	netip.MustParsePrefix("198.51.100.0/24"), netip.MustParsePrefix("203.0.113.0/24"),
	netip.MustParsePrefix("240.0.0.0/4"), netip.MustParsePrefix("2001::/23"),
	netip.MustParsePrefix("2001:db8::/32"), netip.MustParsePrefix("2002::/16"),
	netip.MustParsePrefix("3fff::/20"),
}

var publicIPv6 = netip.MustParsePrefix("2000::/3")

func publicIconIP(ip netip.Addr) bool {
	ip = ip.Unmap()
	if !ip.IsGlobalUnicast() || ip.IsPrivate() || (ip.Is6() && !publicIPv6.Contains(ip)) {
		return false
	}
	for _, prefix := range blockedIconNetworks {
		if prefix.Contains(ip) {
			return false
		}
	}
	return true
}

var siteIconClient = &http.Client{
	Timeout: 4 * time.Second,
	CheckRedirect: func(next *http.Request, previous []*http.Request) error {
		if len(previous) >= 3 || next.URL.Scheme != "https" ||
			next.URL.Host != previous[0].URL.Host || next.URL.User != nil {
			return http.ErrUseLastResponse
		}
		return nil
	},
	Transport: &http.Transport{
		MaxIdleConns:    20,
		IdleConnTimeout: time.Minute,
		DialContext: func(ctx context.Context, network, address string) (net.Conn, error) {
			host, port, err := net.SplitHostPort(address)
			if err != nil || port != "443" {
				return nil, errors.New("invalid favicon address")
			}
			ipAddresses, err := net.DefaultResolver.LookupNetIP(ctx, "ip", host)
			if err != nil {
				return nil, err
			}
			dialer := net.Dialer{}
			for _, ip := range ipAddresses {
				if !publicIconIP(ip) {
					continue
				}
				// Dial the checked address directly; TLS still verifies the original hostname.
				conn, err := dialer.DialContext(ctx, network, net.JoinHostPort(ip.Unmap().String(), port))
				if err == nil {
					return conn, nil
				}
			}
			return nil, errors.New("no reachable public favicon address")
		},
	},
}

func fetchSiteResource(ctx context.Context, address url.URL, allowPrefix bool) []byte {
	request, err := http.NewRequestWithContext(ctx, http.MethodGet, address.String(), nil)
	if err != nil {
		return nil
	}
	response, err := siteIconClient.Do(request)
	if err != nil {
		return nil
	}
	defer response.Body.Close()
	if response.StatusCode != http.StatusOK {
		return nil
	}
	data, err := io.ReadAll(io.LimitReader(response.Body, siteIconLimit+1))
	if err != nil || (!allowPrefix && len(data) > siteIconLimit) {
		return nil
	}
	return data[:min(len(data), siteIconLimit)]
}

func siteIconImage(data []byte) ([]byte, *string) {
	mediaType := http.DetectContentType(data)
	switch mediaType {
	case "image/png", "image/jpeg", "image/gif", "image/webp", "image/x-icon":
		return data, &mediaType
	default:
		return nil, nil
	}
}

func fetchSiteIcon(ctx context.Context, domain string) ([]byte, *string) {
	ctx, cancel := context.WithTimeout(ctx, 5*time.Second)
	defer cancel()
	home := url.URL{Scheme: "https", Host: domain, Path: "/"}
	conventional := home
	conventional.Path = "/favicon.ico"
	if image, mediaType := siteIconImage(fetchSiteResource(ctx, conventional, false)); mediaType != nil {
		return image, mediaType
	}
	if icon := declaredSiteIcon(home, fetchSiteResource(ctx, home, true)); icon != nil {
		return siteIconImage(fetchSiteResource(ctx, *icon, false))
	}
	return nil, nil
}

func declaredSiteIcon(home url.URL, page []byte) *url.URL {
	tokens := html.NewTokenizer(bytes.NewReader(page))
	for {
		switch tokens.Next() {
		case html.ErrorToken:
			return nil
		case html.StartTagToken, html.SelfClosingTagToken:
			token := tokens.Token()
			if token.Data == "body" {
				return nil
			}
			if token.Data != "link" {
				continue
			}
			var rel, href string
			for _, attr := range token.Attr {
				switch attr.Key {
				case "rel":
					rel = attr.Val
				case "href":
					href = attr.Val
				}
			}
			var isIcon bool
			for _, part := range strings.Fields(strings.ToLower(rel)) {
				isIcon = isIcon || part == "icon" || part == "apple-touch-icon"
			}
			if !isIcon || href == "" {
				continue
			}
			link, err := home.Parse(href)
			if err == nil && link.Scheme == home.Scheme && link.Host == home.Host && link.User == nil {
				return link
			}
		}
	}
}

func (s Service) siteIcon(w http.ResponseWriter, r *http.Request, a identity.Session) {
	domain, err := cleanTarget("DOMAIN", r.PathValue("domain"))
	if err != nil || strings.HasSuffix(domain, ".localhost") || strings.HasSuffix(domain, ".local") ||
		strings.HasSuffix(domain, ".internal") || strings.HasSuffix(domain, ".onion") {
		w.WriteHeader(http.StatusNotFound)
		return
	}
	ctx := r.Context()
	var visible bool
	if err := s.DB.QueryRow(ctx, "select "+visibleSite, a.Owner, domain).Scan(&visible); err != nil {
		reply(w, 0, nil, err)
		return
	}
	if !visible {
		w.WriteHeader(http.StatusNotFound)
		return
	}
	var data []byte
	var mediaType *string
	var checkedAt time.Time
	err = s.DB.QueryRow(ctx, `select image,media_type,checked_at from activity_site_icon where owner_id=$1 and domain=$2`,
		a.Owner, domain).Scan(&data, &mediaType, &checkedAt)
	if err != nil && !errors.Is(err, pgx.ErrNoRows) {
		reply(w, 0, nil, err)
		return
	}
	if errors.Is(err, pgx.ErrNoRows) || (mediaType == nil && time.Since(checkedAt) >= missingIconRetry) {
		data, mediaType = fetchSiteIcon(ctx, domain)
		err = s.lock(ctx, a.Owner, func(tx pgx.Tx) error {
			tag, err := tx.Exec(ctx, `insert into activity_site_icon(owner_id,domain,image,media_type)
				select $1,$2,$3,$4 where `+visibleSite+`
				on conflict(owner_id,domain) do update set image=excluded.image,media_type=excluded.media_type,checked_at=now()
				where activity_site_icon.image is null`, a.Owner, domain, data, mediaType)
			if err == nil && tag.RowsAffected() == 0 {
				return tx.QueryRow(ctx, `select image,media_type from activity_site_icon
					where owner_id=$1 and domain=$2 and `+visibleSite, a.Owner, domain).Scan(&data, &mediaType)
			}
			return err
		})
		if err != nil {
			reply(w, 0, nil, err)
			return
		}
	}
	w.Header().Set("Cache-Control", "no-store")
	if mediaType == nil {
		w.WriteHeader(http.StatusNotFound)
		return
	}
	w.Header().Set("Content-Type", *mediaType)
	w.Header().Set("X-Content-Type-Options", "nosniff")
	w.Header().Set("Content-Security-Policy", "default-src 'none'; sandbox")
	_, _ = w.Write(data)
}
