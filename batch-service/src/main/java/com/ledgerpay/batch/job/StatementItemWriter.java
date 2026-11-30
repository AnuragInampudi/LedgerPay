package com.ledgerpay.batch.job;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.Currency;
import java.util.UUID;

import org.springframework.batch.infrastructure.item.Chunk;
import org.springframework.batch.infrastructure.item.ItemWriter;
import org.springframework.stereotype.Component;

import com.ledgerpay.batch.domain.Statement;
import com.ledgerpay.batch.repository.StatementDao;
import com.ledgerpay.batch.service.ReportFiles;
import com.ledgerpay.common.logging.Masking;
import com.ledgerpay.common.money.Money;
import com.ledgerpay.events.Destinations;
import com.ledgerpay.events.StatementGenerated;

import tools.jackson.databind.json.JsonMapper;

/**
 * Writes one chunk of statements: for each, the CSV file, the STATEMENTS row and - the first
 * time only - a StatementGenerated event in the outbox.
 *
 * <p>Spring Batch calls {@code write} inside the chunk's transaction, so the row and its event
 * are committed together or not at all (the transactional outbox again).
 *
 * <p>Idempotent: running the job again for the same month rewrites the file, updates the row
 * (MERGE) and does NOT store a second event - customers get one e-mail per statement.
 */
@Component
public class StatementItemWriter implements ItemWriter<Statement> {

    private final ReportFiles reportFiles;
    private final StatementDao statementDao;
    private final JsonMapper jsonMapper;
    private final Clock clock;

    public StatementItemWriter(ReportFiles reportFiles, StatementDao statementDao, JsonMapper jsonMapper, Clock clock) {
        this.reportFiles = reportFiles;
        this.statementDao = statementDao;
        this.jsonMapper = jsonMapper;
        this.clock = clock;
    }

    @Override
    public void write(Chunk<? extends Statement> chunk) {
        for (Statement statement : chunk) {
            Instant now = clock.instant();
            String period = statement.period().text();
            Path file = reportFiles.writeStatement(statement);

            boolean firstTime = !statementDao.exists(statement.account().id(), period);
            long statementId = statementDao.upsert(statement, file.toString(), now);

            if (firstTime) {
                Money closing = new Money(statement.closingBalance(), Currency.getInstance(statement.account().currency()));
                StatementGenerated event = new StatementGenerated(UUID.randomUUID(),
                        UUID.fromString(statement.account().ownerUserId()),
                        Masking.accountNumber(statement.account().accountNumber()),
                        period, closing.amountText(), statement.account().currency(), now);
                statementDao.insertOutboxEvent(event.eventId(), statementId, event.eventType(),
                        Destinations.STATEMENT_EVENTS, jsonMapper.writeValueAsString(event),
                        "statement-" + period + "-" + statement.account().publicId(), now);
            }
        }
    }
}
