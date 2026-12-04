package web

import (
	"encoding/json"
	"errors"
	"io"
	"net/http"
	"unicode/utf16"
)

func Decode(w http.ResponseWriter, r *http.Request, dest any, limit int64) error {
	decoder := json.NewDecoder(http.MaxBytesReader(w, r.Body, limit))
	if err := decoder.Decode(dest); err != nil {
		return err
	}
	if err := decoder.Decode(new(json.RawMessage)); !errors.Is(err, io.EOF) {
		return errors.New("request must contain one JSON value")
	}
	return nil
}

func TextLength(value string) int {
	return len(utf16.Encode([]rune(value)))
}
