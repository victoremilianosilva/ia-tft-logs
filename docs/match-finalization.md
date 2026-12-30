# Finalização de partida e integridade

A ingestão permanece append-only e idempotente. O produtor confirma a conclusão enviando um manifesto calculado sobre os eventos originais persistidos/produzidos; a API valida estrutura e consistência, mas não interpreta regras internas do TFT.

## Finalização

`POST /v1/ingest/matches/{matchId}/finalize`

Autenticação: `X-Ingest-Token`. O corpo é JSON, limitado a 256 KiB.

```json
{
  "version": "1.0",
  "eventCount": 2,
  "eventsSha256": "<sha256>",
  "eventTypes": {
    "ppo.decision": 2
  },
  "globalSequence": {
    "sequenceMin": 1,
    "sequenceMax": 2,
    "sequenceCount": 2
  },
  "players": [
    {
      "playerId": "player-uuid",
      "eventCount": 2,
      "sequenceMin": 1,
      "sequenceMax": 2,
      "sequenceCount": 2,
      "eventsSha256": "<sha256>"
    }
  ]
}
```

Os hashes são SHA-256 em hexadecimal minúsculo. Para obter `eventsSha256`, ordenar eventos por `event_id` em ordem lexicográfica e calcular o hash UTF-8 da concatenação de `event_id:raw_sha256\n` para cada evento. `raw_sha256` é o SHA-256 do JSON original do envelope, exatamente como persistido. O hash por jogador usa o mesmo algoritmo, considerando somente os eventos daquele jogador, também ordenados por `event_id`.

`eventTypes` deve conter a contagem exata por tipo. `globalSequence` descreve o menor, maior e total de valores `global_sequence` não nulos. Cada jogador declara contagem de eventos e faixa de `player_sequence` não nula, além da quantidade de sequências presentes (`sequenceCount`). A lista de jogadores aceita até oito entradas e não pode repetir `playerId`.

## Estados

- `open`: partida recebendo eventos, ainda sem finalização.
- `finalization_pending`: houve ingestão tardia após uma tentativa de finalização ou uma reabertura manual autorizada; uma nova finalização é necessária.
- `complete`: contagens, tipos, hashes e faixas declaradas conferem e não há lacunas internas nas sequências observadas.
- `incomplete`: existem contagens/faixas divergentes, jogadores ausentes/inesperados ou lacunas de sequência.
- `conflict`: hash global ou de jogador diverge do conteúdo efetivamente armazenado.

A API compara a estrutura e os dados recebidos. Ela não presume que uma sequência comece em 1; compara os extremos e as contagens declarados com os valores observados, detecta lacunas internas e rejeita sequências duplicadas. A ausência de valores de sequência é representada por contagem zero e extremos zero.

## Idempotência e eventos tardios

Repetir a mesma finalização sem que novos eventos tenham chegado retorna o resultado anterior com `idempotent=true`, inclusive quando o resultado anterior foi `incomplete` ou `conflict`, sem criar uma nova entrada de histórico. Uma tentativa com manifesto diferente enquanto a partida ainda está `complete` retorna HTTP 409. Se um evento novo chegar após uma tentativa de finalização (`complete`, `incomplete` ou `conflict`), ele é persistido normalmente e a mesma transação muda o estado para `finalization_pending`, registrando o evento tardio no histórico. Uma reabertura manual controlada também é possível por `POST /v1/ingest/matches/{matchId}/reopen`, com motivo obrigatório de 1 a 256 caracteres; a ação preserva o manifesto e o resultado anterior no histórico. Depois da reabertura, o produtor pode enviar um manifesto atualizado. Nenhum evento tardio é descartado silenciosamente.

Finalizações de estados `incomplete`, `conflict` ou `finalization_pending` podem ser reenviadas para verificação; cada tentativa efetiva fica preservada no histórico.

## Consulta

- `GET /api/v1/matches/{matchId}/integrity` — estado atual e manifesto.
- `GET /api/v1/matches/{matchId}/integrity/history?limit=50&cursor=` — histórico paginado e read-only.

A consulta exige `X-Read-Token`. O histórico usa cursor opaco Base64URL, ordenação decrescente por ID e limite de 1 a 100. O histórico distingue tentativas de finalização e recebimento tardio. A API mantém o manifesto original e o resultado de cada tentativa para permitir auditoria posterior. Uma contagem divergente na finalização significa que eventos esperados ainda não haviam sido recebidos naquele instante; um evento tardio observado é registrado separadamente. Falhas de persistência são sinalizadas pela própria resposta HTTP de ingestão e nunca recebem confirmação positiva: a API não consegue inferir, apenas pela ausência de um evento, se ele está atrasado ou se o produtor não conseguiu persisti-lo.
