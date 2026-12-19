#!/bin/sh
# Synthetic test fixture only. Set MEDIRAG_TEST_OCR_FAIL_FILE in both worker
# and test runner to inject exactly one failure; otherwise execute local OCR.
set -eu
if [ -n "${MEDIRAG_TEST_OCR_FAIL_FILE:-}" ] && [ -f "$MEDIRAG_TEST_OCR_FAIL_FILE" ]; then
    rm -f "$MEDIRAG_TEST_OCR_FAIL_FILE"
    exit 1
fi
exec tesseract "$@"
