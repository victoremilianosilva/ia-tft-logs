package com.ia.tft.logs.mcp;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ia.tft.logs.api.MatchIntegrityHistoryController;
import com.ia.tft.logs.api.ReadOnlyQueryController;
import io.micronaut.mcp.annotations.Tool;
import jakarta.inject.Singleton;

import java.util.Map;

/**
 * Read-only MCP facade over the same query controllers used by the REST API.
 * Results are returned as JSON text to preserve the complete REST response,
 * including raw event envelopes and opaque pagination cursors.
 */
@Singleton
public class TftAuditMcpTools {
    private final ReadOnlyQueryController queries;
    private final MatchIntegrityHistoryController integrityHistory;
    private final ObjectMapper mapper;

    public TftAuditMcpTools(ReadOnlyQueryController queries,
                            MatchIntegrityHistoryController integrityHistory,
                            ObjectMapper mapper) {
        this.queries = queries;
        this.integrityHistory = integrityHistory;
        this.mapper = mapper;
    }

    @Tool(name = "list_matches", description = "Lista partidas armazenadas. Retorna items e nextCursor para paginação. Somente leitura.",
            annotations = @Tool.ToolAnnotations(readOnlyHint = true, destructiveHint = false, idempotentHint = true, openWorldHint = false))
    public String listMatches(int limit, String cursor) throws Exception {
        return json(queries.matches(limit, cursor));
    }

    @Tool(name = "get_match", description = "Obtém metadados e contagem de eventos de uma partida. Somente leitura.",
            annotations = @Tool.ToolAnnotations(readOnlyHint = true, destructiveHint = false, idempotentHint = true, openWorldHint = false))
    public String getMatch(String matchId) throws Exception {
        return json(queries.match(matchId));
    }

    @Tool(name = "get_match_events", description = "Consulta eventos brutos de uma partida. Preserva rawPayload, identidades e sequências. Use nextCursor para percorrer todas as páginas.",
            annotations = @Tool.ToolAnnotations(readOnlyHint = true, destructiveHint = false, idempotentHint = true, openWorldHint = false))
    public String getMatchEvents(String matchId, int limit, String cursor, String playerId, String eventType,
                                 long sequenceMin, long sequenceMax, String from, String to) throws Exception {
        return json(queries.events(matchId, limit, cursor, playerId, eventType, sequenceMin, sequenceMax, from, to));
    }

    @Tool(name = "get_match_decisions", description = "Consulta eventos PPO decision de uma partida, com filtros de jogador, sequência e tempo. Preserva o payload original.",
            annotations = @Tool.ToolAnnotations(readOnlyHint = true, destructiveHint = false, idempotentHint = true, openWorldHint = false))
    public String getMatchDecisions(String matchId, int limit, String cursor, String playerId,
                                    long sequenceMin, long sequenceMax, String from, String to) throws Exception {
        return json(queries.decisions(matchId, limit, cursor, playerId, sequenceMin, sequenceMax, from, to));
    }

    @Tool(name = "get_player_events", description = "Consulta o feed de eventos de um jogador em uma partida. Preserva payloads brutos e cursor.",
            annotations = @Tool.ToolAnnotations(readOnlyHint = true, destructiveHint = false, idempotentHint = true, openWorldHint = false))
    public String getPlayerEvents(String matchId, String playerId, int limit, String cursor, String eventType,
                                  long sequenceMin, long sequenceMax, String from, String to) throws Exception {
        return json(queries.player(matchId, playerId, limit, cursor, eventType, sequenceMin, sequenceMax, from, to));
    }

    @Tool(name = "get_match_diagnostics", description = "Consulta eventos diagnostic.recorded de uma partida, opcionalmente filtrados por jogador e tempo.",
            annotations = @Tool.ToolAnnotations(readOnlyHint = true, destructiveHint = false, idempotentHint = true, openWorldHint = false))
    public String getMatchDiagnostics(String matchId, int limit, String cursor, String playerId,
                                      String from, String to) throws Exception {
        return json(queries.diagnostics(matchId, limit, cursor, playerId, from, to));
    }

    @Tool(name = "get_match_integrity", description = "Obtém o estado de integridade e manifesto persistido de uma partida.",
            annotations = @Tool.ToolAnnotations(readOnlyHint = true, destructiveHint = false, idempotentHint = true, openWorldHint = false))
    public String getMatchIntegrity(String matchId) throws Exception {
        return json(queries.integrity(matchId));
    }

    @Tool(name = "get_match_integrity_history", description = "Consulta o histórico paginado de finalização e integridade de uma partida.",
            annotations = @Tool.ToolAnnotations(readOnlyHint = true, destructiveHint = false, idempotentHint = true, openWorldHint = false))
    public String getMatchIntegrityHistory(String matchId, int limit, String cursor) throws Exception {
        return json(integrityHistory.history(matchId, limit, cursor));
    }

    private String json(Object value) throws Exception {
        return mapper.writeValueAsString(value);
    }
}