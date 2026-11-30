package com.ledgerpay.batch.service;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import org.springframework.stereotype.Service;

import com.ledgerpay.batch.config.BatchJobProperties;
import com.ledgerpay.batch.domain.Discrepancy;
import com.ledgerpay.batch.domain.LedgerLine;
import com.ledgerpay.batch.domain.Statement;
import com.ledgerpay.common.logging.Masking;

/**
 * Writes the CSV files of the jobs with plain {@code java.nio}:
 * <ul>
 *   <li>{@code <outputDir>/reports/recon-<date>.csv} - what a reconciliation run found</li>
 *   <li>{@code <outputDir>/statements/<period>/<account public id>.csv} - one account, one month</li>
 * </ul>
 * A file is written completely on every call (old content is replaced), so writing it again
 * after a restart is harmless.
 */
@Service
public class ReportFiles {

    private final Path outputDir;

    public ReportFiles(BatchJobProperties properties) {
        this.outputDir = Path.of(properties.outputDir());
    }

    public Path writeReconciliationReport(LocalDate businessDate, List<Discrepancy> discrepancies) {
        List<String> lines = new ArrayList<>();
        lines.add("type,accountId,journalId,storedBalance,ledgerBalance,difference");
        for (Discrepancy discrepancy : discrepancies) {
            lines.add(String.join(",",
                    discrepancy.type().name(),
                    text(discrepancy.accountId()),
                    text(discrepancy.journalId()),
                    text(discrepancy.storedBalance()),
                    text(discrepancy.ledgerBalance()),
                    text(discrepancy.difference())));
        }
        return write(outputDir.resolve("reports").resolve("recon-" + businessDate + ".csv"), lines);
    }

    public Path writeStatement(Statement statement) {
        List<String> lines = new ArrayList<>();
        // The account number is masked: a file may be copied around more freely than a database row.
        lines.add("account," + Masking.accountNumber(statement.account().accountNumber()));
        lines.add("period," + statement.period().text());
        lines.add("currency," + statement.account().currency());
        lines.add("openingBalance," + text(statement.openingBalance()));
        lines.add("closingBalance," + text(statement.closingBalance()));
        lines.add("totalDebits," + text(statement.totalDebits()));
        lines.add("totalCredits," + text(statement.totalCredits()));
        lines.add("");
        lines.add("bookedAt,type,direction,amount,balanceAfter,description");
        for (LedgerLine line : statement.lines()) {
            lines.add(String.join(",",
                    line.createdAt().toString(), line.journalType(), line.direction().name(),
                    text(line.amount()), text(line.balanceAfter()), quoted(line.description())));
        }
        // File name = public ID (a UUID): unique, and not sensitive. The masked account number
        // would not do: two accounts can share their last four digits.
        Path file = outputDir.resolve("statements").resolve(statement.period().text())
                .resolve(statement.account().publicId() + ".csv");
        return write(file, lines);
    }

    private static Path write(Path file, List<String> lines) {
        try {
            Files.createDirectories(file.getParent());
            return Files.write(file, lines, StandardCharsets.UTF_8);
        } catch (IOException e) {
            // Checked exceptions do not fit the batch interfaces; wrap it. The step fails and can be restarted.
            throw new UncheckedIOException("Could not write " + file, e);
        }
    }

    private static String text(BigDecimal amount) {
        return amount == null ? "" : amount.toPlainString(); // never scientific notation like 1E+3
    }

    private static String text(Long id) {
        return id == null ? "" : id.toString();
    }

    /** CSV rule: a text field goes in double quotes, and a quote inside it is doubled. */
    private static String quoted(String text) {
        return text == null ? "" : "\"" + text.replace("\"", "\"\"") + "\"";
    }
}
