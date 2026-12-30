# Servidor MCP de auditoria

A própria aplicação ia-tft-logs expõe REST e MCP sobre o mesmo processo, banco SQLite e controladores de consulta. O transporte MCP usa Streamable HTTP em `/mcp`; a API REST existente não muda.

## Ferramentas disponíveis

Todas as ferramentas são estritamente read-only e retornam JSON textual com o mesmo contrato dos endpoints REST:

| Ferramenta MCP | Consulta REST correspondente |
|---|---|
| `list_matches` | `GET /api/v1/matches` |
| `get_match` | `GET /api/v1/matches/{matchId}` |
| `get_match_events` | `GET /api/v1/matches/{matchId}/events` |
| `get_match_decisions` | `GET /api/v1/matches/{matchId}/decisions` |
| `get_player_events` | `GET /api/v1/matches/{matchId}/players/{playerId}` |
| `get_match_diagnostics` | `GET /api/v1/matches/{matchId}/diagnostics` |
| `get_match_integrity` | `GET /api/v1/matches/{matchId}/integrity` |
| `get_match_integrity_history` | `GET /api/v1/matches/{matchId}/integrity/history` |

As consultas de eventos preservam `rawPayload`, identidade, timestamp, sequências e `nextCursor`. Para conjuntos grandes, o cliente deve repetir a chamada com o cursor retornado até `nextCursor` ser nulo/vazio. Limites de página e orçamento de resposta são os mesmos da API REST.

## Inicialização

Requisitos: JDK 21 e Maven 3.9+.

```bash
mvn clean verify
mvn mn:run
```

Endpoint local: `http://127.0.0.1:8080/mcp`. Em produção, publique por HTTPS atrás de reverse proxy e mantenha a aplicação vinculada a loopback.

## Autenticação

Por padrão, MCP e REST exigem `X-Read-Token`, validado pelo hash `READ_TOKEN_SHA256`. A configuração de teste `AUTH_DISABLED=true` desativa autenticação nas rotas REST protegidas e no MCP, mas mantém rate limiting e limites de consulta. A opção também desativa a autenticação da ingestão; portanto, use-a somente em ambiente isolado e temporário, preferencialmente com `API_HOST=127.0.0.1`. Nunca habilite esse modo em uma instância pública ou em produção.

Exemplo PowerShell para teste local:

```powershell
$env:AUTH_DISABLED = "true"
$env:API_HOST = "127.0.0.1"
mvn mn:run
```

Para voltar à autenticação normal:

```powershell
Remove-Item Env:AUTH_DISABLED
```

Configure `READ_TOKEN_SHA256` e envie o token original no header `X-Read-Token` quando executar sem modo de teste. Não coloque tokens em URLs, argumentos MCP, logs ou arquivos versionados.

## Teste com MCP Inspector

Com a aplicação iniciada em modo de teste local, configure o MCP Inspector com transporte Streamable HTTP e URL `http://127.0.0.1:8080/mcp`. A disponibilidade do Inspector é independente do servidor e não é empacotada nesta aplicação.
