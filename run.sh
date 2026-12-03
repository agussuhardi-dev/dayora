#!/usr/bin/env bash
set -euo pipefail
export NG_CLI_ANALYTICS=false

mode=local
case "${1:-}" in
  "") ;;
  --remote) mode=remote ;;
  -h|--help) echo 'Penggunaan: ./run.sh [--remote]'; exit 0 ;;
  *) echo 'Penggunaan: ./run.sh [--remote]' >&2; exit 2 ;;
esac
if (( $# > 1 )); then
  echo 'Penggunaan: ./run.sh [--remote]' >&2
  exit 2
fi

root="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
if [[ -f "$root/.env" ]]; then
  set -a
  # shellcheck disable=SC1091
  source "$root/.env"
  set +a
fi

for program in mvn npm curl; do
  command -v "$program" >/dev/null || { echo "$program tidak ditemukan." >&2; exit 1; }
done
[[ -d "$root/frontend/node_modules" ]] || { echo 'Jalankan npm install di frontend terlebih dahulu.' >&2; exit 1; }

if [[ "$mode" == local ]]; then
  command -v docker >/dev/null || { echo 'Docker tidak ditemukan.' >&2; exit 1; }
  export POSTGRES_DB=dayora_fresh POSTGRES_USER=dayora POSTGRES_PASSWORD=dayora-dev POSTGRES_PORT=55432
  export DATABASE_URL="jdbc:postgresql://127.0.0.1:$POSTGRES_PORT/$POSTGRES_DB"
  export DATABASE_USERNAME="$POSTGRES_USER" DATABASE_PASSWORD="$POSTGRES_PASSWORD"
else
  : "${DATABASE_URL:?Isi DATABASE_URL di .env untuk --remote}"
  : "${DATABASE_USERNAME:?Isi DATABASE_USERNAME di .env untuk --remote}"
  : "${DATABASE_PASSWORD:?Isi DATABASE_PASSWORD di .env untuk --remote}"
fi

# The Angular development proxy expects the backend on port 8080.
export SERVER_ADDRESS=127.0.0.1 SERVER_PORT=8080 SESSION_COOKIE_SECURE=false

if [[ -n "${FIREBASE_PROJECT_ID:-}" && -n "${GOOGLE_APPLICATION_CREDENTIALS:-}" ]]; then
  adc_path="$GOOGLE_APPLICATION_CREDENTIALS"
  [[ "$adc_path" == /* ]] || adc_path="$root/$adc_path"
  if [[ ! -f "$adc_path" && -n "${FIREBASE_CREDENTIALS_FILE:-}" ]]; then
    adc_path="$FIREBASE_CREDENTIALS_FILE"
    [[ "$adc_path" == /* ]] || adc_path="$root/$adc_path"
  fi
  if [[ -f "$adc_path" ]]; then
    export GOOGLE_APPLICATION_CREDENTIALS="$adc_path"
  else
    echo 'Peringatan: file kredensial Firebase tidak ditemukan. FCM dinonaktifkan untuk sesi ini.' >&2
    unset FIREBASE_PROJECT_ID GOOGLE_APPLICATION_CREDENTIALS
  fi
fi

if [[ -n "${DAYORA_BOOTSTRAP_ADMIN_USERNAME:-}" && -z "${DAYORA_BOOTSTRAP_ADMIN_PASSWORD:-}" ]]; then
  echo 'DAYORA_BOOTSTRAP_ADMIN_PASSWORD wajib jika username bootstrap diatur.' >&2
  exit 1
fi

for port in 8080 4200; do
  if (echo > "/dev/tcp/127.0.0.1/$port") 2>/dev/null; then
    echo "Port $port sudah dipakai. Hentikan proses yang menggunakannya sebelum menjalankan Dayora." >&2
    exit 1
  fi
done

if [[ "$mode" == local ]]; then
  echo 'Database: PostgreSQL lokal dayora_fresh pada 127.0.0.1:55432'
  docker compose -p dayora-fresh -f "$root/backend/compose.yaml" up -d --wait
else
  echo 'Database: koneksi DATABASE_URL dari .env atau environment'
fi

# Give the two launchers separate process groups for clean shutdown of their children.
set -m
backend_pid=""
frontend_pid=""

cleanup() {
  for pid in "$frontend_pid" "$backend_pid"; do
    if [[ -n "$pid" ]]; then
      kill -TERM -- "-$pid" 2>/dev/null || true
    fi
  done
  wait 2>/dev/null || true
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

wait_until_ready() {
  local label="$1" pid="$2" url="$3" attempt
  for ((attempt=0; attempt<120; attempt++)); do
    if ! kill -0 "$pid" 2>/dev/null; then
      echo "$label berhenti sebelum siap. Periksa log di atas." >&2
      return 1
    fi
    if curl --silent --fail --max-time 2 "$url" >/dev/null; then
      return 0
    fi
    sleep 1
  done
  echo "$label belum siap setelah menunggu. Periksa log di atas." >&2
  return 1
}

(cd "$root/backend" && exec mvn -q spring-boot:run) &
backend_pid=$!
echo 'Menunggu backend dan migrasi Liquibase…'
wait_until_ready 'Backend' "$backend_pid" 'http://127.0.0.1:8080/actuator/health'

(cd "$root/frontend" && exec npm start -- --host 127.0.0.1 --port 4200) &
frontend_pid=$!
wait_until_ready 'Frontend' "$frontend_pid" 'http://127.0.0.1:4200/'

echo 'Backend: http://127.0.0.1:8080'
echo 'Frontend: http://127.0.0.1:4200'
echo 'Ctrl+C menghentikan backend dan frontend. PostgreSQL lokal tetap berjalan.'

while kill -0 "$backend_pid" 2>/dev/null && kill -0 "$frontend_pid" 2>/dev/null; do
  sleep 1
done
echo 'Salah satu proses berhenti; menghentikan proses lainnya.' >&2
exit 1
