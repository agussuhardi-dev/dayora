FROM --platform=$BUILDPLATFORM golang:1.25-alpine AS build
WORKDIR /src
COPY go.mod go.sum ./
RUN --mount=type=cache,target=/go/pkg/mod go mod download
COPY . .
ARG TARGETOS TARGETARCH
RUN --mount=type=cache,target=/go/pkg/mod --mount=type=cache,target=/root/.cache/go-build \
    CGO_ENABLED=0 GOOS=$TARGETOS GOARCH=$TARGETARCH go build -trimpath -o /out/dayora ./cmd/dayora

FROM alpine:3.23
RUN apk add --no-cache ca-certificates && addgroup -g 10001 dayora && adduser -D -H -u 10001 -G dayora dayora
COPY --from=build /out/dayora /usr/local/bin/dayora
USER 10001:10001
EXPOSE 81
CMD ["/bin/sh", "-c", "dayora migrate && exec dayora"]
