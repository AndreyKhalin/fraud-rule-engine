#!/bin/sh
set -eu
for i in 1 2 3 4 5 6; do
  printf '{"id":"gen-%s","cardId":"demo-generator","amount":10,"country":"BG","timestamp":"2026-12-28T12:00:00Z"}\n' "$i"
done
