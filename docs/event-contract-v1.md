# Contrato de eventos — v1

**Status:** contrato inicial para implementação.  
**Media type:** `application/x-ndjson; charset=utf-8`  
**Endpoint previsto:** `POST /v1/ingest/events` (implementado em issue posterior).  
**Encoding:** UTF-8, uma linha JSON compacta por evento, terminada por LF.

## 1. Regras fundamentais

O schema JSON Schema Draft 2020-12 correspondente está em [schemas/event-envelope-v1.schema.json](../schemas/event-envelope-v1.schema.json). Ele valida somente o envelope mínimo e permite propriedades adicionais para preservar evolução e campos ainda desconhecidos.

1. O Viewer cria um `event_id` UUID antes de gravar o evento na outbox.
2. O evento completo é imutável depois de enfileirado. Retry reutiliza o mesmo ID e o mesmo conteúdo.
3. Cada linha é um objeto JSON válido e independente. Não usar pretty-print nem quebras de linha dentro do objeto (strings devem escapar newline como `\\n`).
4. O servidor armazena a linha UTF-8 original, sem parse + reserialização, antes de criar projeções para consulta.
5. Campos desconhecidos são preservados. Campos opcionais ausentes permanecem ausentes; `null`, zero, `false` e string vazia são valores distintos.
6. O servidor não inventa identidade, sequência, estratégia, ação, logits, máscara ou timestamp de ocorrência.
7. `schema_version` identifica o formato do envelope. A versão v1 é compatível com campos adicionais; alterações incompatíveis exigem nova versão.

## 2. Envelope

Exemplo ilustrativo:

```json
{
  "schema_version": "1.0",
  "event_id": "01941f2e-7b31-7a22-9d8f-0b1a2c3d4e5f",
  "event_type": "ppo.decision",
  "occurred_at": "2026-12-30T14:20:31.482Z",
  "producer": {
    "name": "tft-manager-viewer",
    "version": "0.9.0",
    "session_id": "viewer-session-uuid"
  },
  "match": {
    "match_id": "01941f00-1111-7000-8000-000000000001",
    "engine_instance_id": "engine-instance-if-available",
    "engine_match_id": "engine-match-if-available"
  },
  "identity": {
    "player_id": "player-opaque-id",
    "seat": 3,
    "global_sequence": 812,
    "player_sequence": 107,
    "decision_sequence": 42
  },
  "payload": {
    "action_mask": [true, true, false],
    "logits": [0.25, -0.7, 1.1],
    "selected_action": "BUY_XP",
    "strategy": "PRESERVE_WIN_STREAK",
    "observation": {},
    "future_or_unknown_field": "must survive ingestion"
  }
}
```

### Campos obrigatórios do envelope v1

| Campo | Tipo | Regra |
|---|---|---|
| `schema_version` | string | Obrigatório; `1.0` nesta versão. |
| `event_id` | string UUID | Obrigatório; único e imutável. |
| `event_type` | string | Obrigatório; nome estável, não vazio. |
| `occurred_at` | string RFC 3339 | Obrigatório quando o produtor conhece o instante de ocorrência. Para eventos legados sem relógio confiável, usar a regra de timestamp ausente da seção abaixo; não usar horário de envio como ocorrência. |
| `match.match_id` | string UUID | Obrigatório; identidade da partida no sistema produtor. |
| `payload` | object | Obrigatório; pode ser vazio se o evento for apenas marcador. |

### Campos opcionais

- `producer.name`, `producer.version`, `producer.session_id`;
- `match.engine_instance_id`, `match.engine_match_id`;
- `identity.player_id`, `identity.seat`, `identity.global_sequence`, `identity.player_sequence`, `identity.decision_sequence`.

Para preservar eventos de origem incompletos, `occurred_at` pode ser omitido quando realmente indisponível. O servidor registra `received_at` separadamente, com relógio UTC da VPS; esse campo nunca substitui `occurred_at`. Ausência de campos opcionais não torna o evento inválido.

### Identificadores

- `match_id`: UUID criado pelo Viewer no início da sessão e reutilizado em todos os eventos da partida.
- `engine_instance_id` / `engine_match_id`: referências do engine, se existirem.
- `player_id`: identificador opaco e estável dentro da partida. Não usar `seat` como chave primária.
- `event_id`: UUID criado uma única vez por evento. UUIDv7 é recomendado para ordenabilidade temporal, mas UUIDv4 também é aceito; o servidor não depende da ordenação do UUID.
- `global_sequence`: sequência crescente dentro da partida.
- `player_sequence`: sequência crescente dentro da identidade do jogador na partida.
- `decision_sequence`: sequência crescente de decisões do agente/jogador na partida.

Sequências devem ser inteiros positivos. Só emitir quando a origem puder garantir sua semântica. Não reutilizar sequência para eventos diferentes dentro do mesmo escopo. Eventos sem sequência continuam válidos.

## 3. Transporte em lote

O corpo é NDJSON: uma linha por evento. Exemplo:

```text
{"schema_version":"1.0","event_id":"...","event_type":"match.started","match":{"match_id":"..."},"payload":{}}
{"schema_version":"1.0","event_id":"...","event_type":"player.joined","match":{"match_id":"..."},"identity":{"player_id":"p1"},"payload":{"seat":1}}
```

Limites iniciais:
- até 256 eventos por requisição;
- até 256 KiB por linha/evento, incluindo envelope;
- até 4 MiB por corpo HTTP;
- linha em branco não representa evento e deve ser rejeitada/contabilizada como erro de formato;
- corpo acima dos limites deve ser rejeitado antes de acumular o conteúdo inteiro em memória, sempre que suportado pela camada HTTP.

O cliente pode enviar menos eventos. Em timeout ou desconexão, deve reenviar os eventos não confirmados com o mesmo `event_id` e conteúdo idêntico.

## 4. Resposta de ingestão

Formato conceitual; códigos HTTP e detalhes serão implementados na issue de ingestão:

```json
{
  "batch_id": "server-generated-id",
  "results": [
    {"event_id": "id-1", "status": "persisted"},
    {"event_id": "id-2", "status": "duplicate"},
    {"event_id": "id-3", "status": "conflict", "code": "EVENT_ID_PAYLOAD_MISMATCH"}
  ]
}
```

Estados por evento:
- `persisted`: novo evento commitado no SQLite;
- `duplicate`: mesmo `event_id` e mesmos bytes já persistidos;
- `rejected`: envelope inválido ou limite excedido; resposta informa motivo sem ecoar payload sensível;
- `conflict`: `event_id` já existe com bytes diferentes; registro original não é alterado.

O servidor só pode responder `persisted` ou `duplicate` após confirmar que a persistência correspondente foi concluída. Uma falha de banco nunca deve produzir confirmação positiva. Um lote não precisa ser atomicamente tudo-ou-nada: o resultado é por evento. Eventos aceitos e commitados permanecem confirmados mesmo se outro item do lote falhar.

## 5. Idempotência e bytes

A comparação de duplicata usa os bytes originais UTF-8 da linha JSON, excluindo apenas o terminador LF/CRLF do transporte. Portanto, mudar espaços, ordem de propriedades ou representação numérica mantendo o mesmo `event_id` é conflito, não duplicata. Essa regra incentiva retry literal e torna divergências detectáveis.

O servidor armazena:
- `event_id` e metadados validados em colunas indexáveis;
- `received_at` gerado pelo servidor;
- linha JSON original completa, em UTF-8, sem reserialização.

Não armazenar apenas uma projeção DTO. Falha ao interpretar um campo opcional ou desconhecido não pode descartar o evento inteiro. Erros em campos obrigatórios do envelope são rejeição explícita, mantendo o payload de erro limitado e sem ecoar conteúdo completo.

## 6. Tipos de evento

Tipos iniciais sugeridos (extensíveis):

| `event_type` | Conteúdo esperado em `payload` |
|---|---|
| `match.started` | Metadados iniciais e origem da partida. |
| `match.metadata` | Atualizações de metadados não destrutivas. |
| `player.joined` / `player.metadata` | Identidade, seat e metadados do jogador. |
| `ppo.decision` | Observation/context, logits brutos, action mask, ação escolhida, estratégia e sequência temporal, conforme capturado. |
| `action.execution` | Ação executada, origem (policy/fallback/forced), resultado e vínculo à decisão, se disponível. |
| `strategy.observed` | Estratégia selecionada/ativa e evidência de contexto. |
| `snapshot.captured` | Snapshot semântico e versão do produtor. |
| `economy.observed` | Gold, nível, XP, rerolls e demais dados econômicos capturados. |
| `reward.recorded` | Componentes e valores de reward observados, sem recalcular no servidor. |
| `engine.event` | Evento bruto relevante do engine. |
| `diagnostic.recorded` | Diagnóstico e proveniência. |
| `match.finalization_requested` | Manifesto/declaração de encerramento definida pela issue de integridade. |

A API mantém `event_type` desconhecido como dado genérico válido se o envelope estiver correto. Não inferir semântica a partir de nomes de campos dentro do payload.

## 7. Ordenação e lacunas

Eventos podem chegar fora de ordem. A API preserva as sequências fornecidas e não espera que um evento anterior chegue antes do posterior. Não renumerar e não compactar lacunas.

Ordenação determinística de leitura:
1. sequência aplicável quando presente;
2. `occurred_at` quando presente;
3. `event_id` como desempate estável.

A consulta deve deixar claro qual sequência está usando. Sequências ausentes não são tratadas como zero.

## 8. Compatibilidade

- Adições de campos opcionais são compatíveis; servidores preservam os campos desconhecidos.
- Campo obrigatório ausente, tipo inválido em campo obrigatório ou `schema_version` não suportada resulta em rejeição explícita.
- Uma versão futura pode ser armazenada em modo opaco se o envelope mínimo de roteamento continuar compreensível; até existir suporte implementado, o comportamento padrão é rejeitar com código de versão não suportada, sem perder o evento na outbox do Viewer.
- Nunca converter `null` em ausência, boolean em inteiro ou número em string.
- `payload` não deve ser remodelado por DTOs específicos de tipo na camada de ingestão.

## 9. Exemplo de preservação de dados PPO

O payload real pode evoluir. Exemplo abreviado apenas para ilustrar que arrays, máscaras, logits e campos adicionais permanecem no documento original:

```json
{
  "schema_version": "1.0",
  "event_id": "01941f2e-7b31-7a22-9d8f-0b1a2c3d4e5f",
  "event_type": "ppo.decision",
  "match": {"match_id": "01941f00-1111-7000-8000-000000000001"},
  "identity": {
    "player_id": "player-opaque-id",
    "global_sequence": 812,
    "player_sequence": 107,
    "decision_sequence": 42
  },
  "payload": {
    "action_mask": [true, false, true],
    "logits": [0.2, -1.0, 0.7],
    "selected_action": "MOVE_BENCH",
    "active_strategy": "PRESERVE_WIN_STREAK",
    "observation": {"contract": "producer-defined"},
    "execution": {"source": "policy"},
    "additional_fields": {"preserve": true}
  }
}
```

O contrato não afirma que todos esses campos já são capturados pelo Viewer. A integração futura deve inventariar o produtor real e enviar o que existe, sem preencher lacunas artificialmente.
