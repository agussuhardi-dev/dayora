# Compile platform-independent Angular assets on the builder's native architecture.
FROM --platform=$BUILDPLATFORM node:24-alpine AS build
WORKDIR /app
COPY package.json package-lock.json ./
RUN --mount=type=cache,target=/root/.npm npm ci --prefer-offline --no-audit --no-fund
COPY . .
# Keep TypeScript in the main process so it shares the Node heap limit.
RUN NODE_OPTIONS="--max-old-space-size=512 --max-semi-space-size=8" \
    NG_BUILD_MAX_WORKERS=1 NG_BUILD_PARALLEL_TS=0 \
    GOMAXPROCS=2 GOMEMLIMIT=256MiB npm run build

FROM nginx/nginx-unprivileged:alpine
COPY nginx.conf /etc/nginx/conf.d/default.conf
COPY --from=build /app/dist/frontend/browser /usr/share/nginx/html
USER 101:101
EXPOSE 80
