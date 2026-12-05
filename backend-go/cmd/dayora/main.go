package main

import (
	"context"
	"errors"
	"fmt"
	"log/slog"
	"net/http"
	"os"
	"os/signal"
	"strconv"
	"sync"
	"syscall"
	"time"

	"dev.agussuhardi.dayora/internal/activity"
	"dev.agussuhardi.dayora/internal/analytics"
	"dev.agussuhardi.dayora/internal/cutover"
	"dev.agussuhardi.dayora/internal/focus"
	"dev.agussuhardi.dayora/internal/habit"
	"dev.agussuhardi.dayora/internal/identity"
	"dev.agussuhardi.dayora/internal/planning"
	"dev.agussuhardi.dayora/internal/push"
	"dev.agussuhardi.dayora/internal/syncapi"
	"dev.agussuhardi.dayora/internal/wear"
	"dev.agussuhardi.dayora/internal/web"
	"dev.agussuhardi.dayora/migrations"
	"github.com/jackc/pgx/v5/pgxpool"
	_ "time/tzdata"
)

func main() {
	if err := run(os.Args[1:]); err != nil {
		slog.Error("dayora", "error", err)
		os.Exit(1)
	}
}

func run(args []string) error {
	if len(args) > 1 || (len(args) == 1 && args[0] != "migrate" && args[0] != "import-spring") {
		return errors.New("usage: dayora [migrate|import-spring]")
	}
	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer stop()

	dsn := os.Getenv("DAYORA_GO_DATABASE_URL")
	if dsn == "" {
		return errors.New("DAYORA_GO_DATABASE_URL is required")
	}
	poolConfig, err := pgxpool.ParseConfig(dsn)
	if err != nil {
		return errors.New("invalid DAYORA_GO_DATABASE_URL")
	}
	poolConfig.ConnConfig.RuntimeParams["search_path"] = "public"
	pool, err := pgxpool.NewWithConfig(ctx, poolConfig)
	if err != nil {
		return fmt.Errorf("open PostgreSQL pool: %w", err)
	}
	defer pool.Close()
	if len(args) == 1 {
		if args[0] == "import-spring" {
			source := os.Getenv("DAYORA_SPRING_DATABASE_URL")
			if source == "" {
				return errors.New("DAYORA_SPRING_DATABASE_URL is required for import-spring")
			}
			return cutover.Import(ctx, pool, source)
		}
		migrationCtx, cancel := context.WithTimeout(ctx, 2*time.Minute)
		defer cancel()
		return migrations.Apply(migrationCtx, pool)
	}
	startupCtx, cancel := context.WithTimeout(ctx, 10*time.Second)
	err = migrations.Verify(startupCtx, pool)
	if err == nil {
		err = identity.BootstrapAdmin(startupCtx, pool, os.Getenv("DAYORA_BOOTSTRAP_ADMIN_USERNAME"),
			os.Getenv("DAYORA_BOOTSTRAP_ADMIN_PASSWORD"), os.Getenv("DAYORA_BOOTSTRAP_ADMIN_TIMEZONE"))
	}
	cancel()
	if err != nil {
		return err
	}

	address := os.Getenv("DAYORA_GO_LISTEN")
	if address == "" {
		address = "127.0.0.1:8081"
	}
	secure := false
	if value := os.Getenv("SESSION_COOKIE_SECURE"); value != "" {
		secure, err = strconv.ParseBool(value)
		if err != nil {
			return errors.New("invalid SESSION_COOKIE_SECURE")
		}
	}
	notification := push.New(ctx, pool)
	handler, err := routes(pool, secure, notification)
	if err != nil {
		return err
	}
	server := &http.Server{
		Addr: address, Handler: http.TimeoutHandler(handler, 25*time.Second, "Request timeout"),
		ReadHeaderTimeout: 5 * time.Second, ReadTimeout: 15 * time.Second,
		WriteTimeout: 30 * time.Second, IdleTimeout: 60 * time.Second,
	}
	workerCtx, stopWorker := context.WithCancel(ctx)
	var workers sync.WaitGroup
	for _, work := range []func(context.Context){
		focus.Service{DB: pool}.RunWorker,
		habit.Habits{DB: pool}.RunNotifications,
		notification.Run,
		func(ctx context.Context) { identity.CleanupSessions(ctx, pool) },
	} {
		workers.Go(func() { work(workerCtx) })
	}
	defer func() { stopWorker(); workers.Wait() }()
	finished := make(chan error, 1)
	go func() { finished <- server.ListenAndServe() }()
	select {
	case err := <-finished:
		return err
	case <-ctx.Done():
		shutdown, cancel := context.WithTimeout(context.Background(), 10*time.Second)
		defer cancel()
		return server.Shutdown(shutdown)
	}
}

func newHandler(pool *pgxpool.Pool, secure bool) (http.Handler, error) {
	return routes(pool, secure, push.New(context.Background(), pool))
}

func routes(pool *pgxpool.Pool, secure bool, notification *push.Service) (http.Handler, error) {
	auth, err := identity.New(pool, secure)
	if err != nil {
		return nil, err
	}
	mux := http.NewServeMux()
	auth.Routes(mux)
	notification.Routes(mux, auth)
	activity.Service{DB: pool}.Routes(mux, auth)
	wear.Relay{DB: pool}.Routes(mux, auth)
	focus.Service{DB: pool}.Routes(mux, auth)
	habitStore := habit.Habits{DB: pool}
	habitStore.Routes(mux, auth)
	habit.Counter{Habits: habitStore, PauseFocus: focus.PauseForHabit}.Routes(mux, auth)
	planning.Planning{DB: pool}.Routes(mux, auth)
	syncapi.Sync{DB: pool}.Routes(mux, auth)
	mux.HandleFunc("GET /api/habits/templates", auth.Require(habit.Templates{DB: pool}.List))
	reports := analytics.Handler{DB: pool}
	mux.HandleFunc("GET /api/analytics/summary", auth.Require(func(w http.ResponseWriter, r *http.Request, s identity.Session) {
		reports.Serve(w, r, s.Owner, false)
	}))
	mux.HandleFunc("GET /api/analytics/daily", auth.Require(func(w http.ResponseWriter, r *http.Request, s identity.Session) {
		reports.Serve(w, r, s.Owner, true)
	}))
	mux.HandleFunc("GET /actuator/health", func(w http.ResponseWriter, r *http.Request) {
		probe, cancel := context.WithTimeout(r.Context(), 2*time.Second)
		defer cancel()
		if err := pool.Ping(probe); err != nil {
			web.JSON(w, http.StatusServiceUnavailable, map[string]string{"status": "DOWN"})
			return
		}
		web.JSON(w, http.StatusOK, map[string]string{"status": "UP"})
	})
	return mux, nil
}
