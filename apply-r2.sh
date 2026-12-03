#!/bin/sh
# Rode na raiz do repositório (csw-pulsepass), depois de descompactar o kit por cima.
set -e
python3 - <<'PY'
import re
p='AGENTS.md'; s=open(p,encoding='utf-8').read()
new="""## Escopo atual
Estamos construindo o **produto completo (release R2, Pacote 4)**. R1 já está integrado. Escopo e critérios: `docs/specs/scope-r2.md`, `docs/specs/acceptance-r2.md`, `api-ticket.md`, `api-analytics.md`, `api-r2-extensions.md`. Prompts: `docs/ai-process/PROMPTS-R2.md`.
"""
s2=re.sub(r"## Escopo atual\n.*?(?=\n## )",new,s,count=1,flags=re.S)
if s2==s: print("AVISO: seção 'Escopo atual' não encontrada; edite o AGENTS.md à mão.")
open(p,'w',encoding='utf-8').write(s2)
PY
echo "ok"
