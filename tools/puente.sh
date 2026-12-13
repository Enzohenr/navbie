#!/bin/bash
# uso: cmd.sh "<comando>" [timeout_s]
API=https://api.github.com/repos/Enzohenr/hola-ktm/issues/1/comments
CMD="$1"; TO=${2:-40}
ID=$(python3 -c "import json,sys;print(json.dumps({'body':'CMD '+sys.argv[1]}))" "$CMD" | curl -sS -m 20 -X POST $API -H "Content-Type: application/json" -H "Accept: application/vnd.github+json" -d @- | python3 -c "import json,sys;print(json.load(sys.stdin)['id'])")
echo "enviado $ID: $CMD"
for i in $(seq 1 $((TO/3))); do
  sleep 3
  SINCE=$(date -u -d '-10 minutes' +%Y-%m-%dT%H:%M:%SZ)
  R=$(curl -sS -m 20 "$API?per_page=100&since=$SINCE" | python3 -c "
import json,sys
for c in json.load(sys.stdin):
    if c['body'].startswith('RESP $ID'): print(c['body']); break")
  if [ -n "$R" ]; then echo "$R"; exit 0; fi
done
echo "(sin respuesta en ${TO}s)"
