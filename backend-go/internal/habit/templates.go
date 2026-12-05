package habit

import (
	"log/slog"
	"net/http"

	"dev.agussuhardi.dayora/internal/identity"
	"dev.agussuhardi.dayora/internal/web"
	"github.com/jackc/pgx/v5"
	"github.com/jackc/pgx/v5/pgxpool"
)

type Templates struct{ DB *pgxpool.Pool }

type template struct {
	Code               string  `json:"code"`
	Category           string  `json:"category"`
	Name               string  `json:"name"`
	NameID             string  `json:"nameId"`
	Emoji              string  `json:"emoji"`
	DailyTargetMinutes *int    `json:"dailyTargetMinutes"`
	Frequency          string  `json:"frequency"`
	Weekdays           *string `json:"weekdays"`
}

func (t Templates) List(w http.ResponseWriter, r *http.Request, _ identity.Session) {
	rows, err := t.DB.Query(r.Context(), `select code,category,name,name_id,emoji,daily_target_minutes,
		case when weekdays is null then 'DAILY' else 'WEEKLY' end,weekdays
		from habit_template order by category,name,code`)
	if err != nil {
		templateError(w, err)
		return
	}
	items, err := pgx.CollectRows(rows, pgx.RowToStructByPos[template])
	if err != nil {
		templateError(w, err)
		return
	}
	web.JSON(w, http.StatusOK, items)
}

func templateError(w http.ResponseWriter, err error) {
	slog.Error("list habit templates", "error", err)
	web.Error(w, http.StatusInternalServerError)
}
