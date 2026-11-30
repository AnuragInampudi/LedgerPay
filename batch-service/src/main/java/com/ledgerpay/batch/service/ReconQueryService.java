package com.ledgerpay.batch.service;

import java.time.LocalDate;
import java.util.List;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.ledgerpay.batch.domain.Discrepancy;
import com.ledgerpay.batch.repository.ReconDao;
import com.ledgerpay.batch.repository.ReconDao.ReconRun;

/** Answers "what did reconciliation find on this date?" for the admin API. */
@Service
public class ReconQueryService {

    /** A run together with everything it found. */
    public record ReconRunView(ReconRun run, List<Discrepancy> discrepancies) {
    }

    private final ReconDao reconDao;

    public ReconQueryService(ReconDao reconDao) {
        this.reconDao = reconDao;
    }

    /** The runs for a business date, newest first. */
    @Transactional(readOnly = true)
    public List<ReconRunView> runsOn(LocalDate businessDate) {
        return reconDao.runsOn(businessDate).stream()
                .map(run -> new ReconRunView(run, reconDao.discrepanciesOf(run.id())))
                .toList();
    }
}
