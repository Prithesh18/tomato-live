package com.tomato.live.dispatch;

import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/** Takes due jobs from the queue table. SKIP LOCKED makes it safe to run several workers. */
@Component
public class DispatchWorker {
    private static final Logger log = LoggerFactory.getLogger(DispatchWorker.class);

    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final DispatchService dispatch;

    public DispatchWorker(JdbcTemplate db, TransactionTemplate tx, DispatchService dispatch) {
        this.db = db;
        this.tx = tx;
        this.dispatch = dispatch;
    }

    @Scheduled(fixedDelay = 200)
    public void tick() {
        for (int i = 0; i < 200 && runOne(); i++) {
            // keep going while jobs are due
        }
    }

    public boolean runOne() {
        Long[] claimed = new Long[1];
        try {
            return tx.execute(s -> {
                List<Map<String, Object>> rows = db.queryForList("""
                        DELETE FROM jobs WHERE id = (
                            SELECT id FROM jobs WHERE run_at <= now()
                            ORDER BY order_id, id FOR UPDATE SKIP LOCKED LIMIT 1)
                        RETURNING id, type, order_id, offer_id""");
                if (rows.isEmpty()) return false;
                Map<String, Object> job = rows.get(0);
                claimed[0] = ((Number) job.get("id")).longValue();
                long orderId = ((Number) job.get("order_id")).longValue();
                if ("DISPATCH".equals(job.get("type"))) {
                    dispatch.offer(orderId);
                } else {
                    dispatch.expire(orderId, ((Number) job.get("offer_id")).longValue());
                }
                return true;
            });
        } catch (RuntimeException e) {
            // The rollback put the job back. Delay it so one bad job cannot block the queue.
            log.warn("Job {} failed, retrying later", claimed[0], e);
            if (claimed[0] == null) return false;
            db.update("UPDATE jobs SET run_at = now() + interval '5 seconds' WHERE id = ?", claimed[0]);
            return true;
        }
    }
}
