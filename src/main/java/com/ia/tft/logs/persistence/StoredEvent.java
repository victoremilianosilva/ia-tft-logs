package com.ia.tft.logs.persistence;

public record StoredEvent(
        String eventId,
        String matchId,
        String schemaVersion,
        String eventType,
        String occurredAt,
        String receivedAt,
        String producerName,
        String producerVersion,
        String sessionId,
        String engineInstanceId,
        String engineMatchId,
        String playerId,
        Integer seat,
        Long globalSequence,
        Long playerSequence,
        Long decisionSequence,
        String strategy,
        String rawJson
) {
}
