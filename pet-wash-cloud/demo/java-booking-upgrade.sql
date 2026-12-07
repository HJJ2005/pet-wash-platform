USE pet_user;

SET @role_ddl = IF(
    EXISTS (SELECT 1 FROM information_schema.COLUMNS
            WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'user' AND COLUMN_NAME = 'role'),
    'SELECT 1',
    'ALTER TABLE `user` ADD COLUMN role VARCHAR(16) NOT NULL DEFAULT ''CUSTOMER'''
);
PREPARE apply_role FROM @role_ddl;
EXECUTE apply_role;
DEALLOCATE PREPARE apply_role;

USE pet_order;

CREATE TABLE IF NOT EXISTS appointment_slot_guard (
    slot_number INT NOT NULL,
    revision BIGINT NOT NULL DEFAULT 0,
    PRIMARY KEY (slot_number)
) ENGINE=InnoDB;

INSERT IGNORE INTO appointment_slot_guard (slot_number)
SELECT tens.n * 10 + units.n
FROM (SELECT 0 AS n UNION ALL SELECT 1 UNION ALL SELECT 2 UNION ALL SELECT 3 UNION ALL SELECT 4) tens
CROSS JOIN (SELECT 0 AS n UNION ALL SELECT 1 UNION ALL SELECT 2 UNION ALL SELECT 3 UNION ALL SELECT 4
            UNION ALL SELECT 5 UNION ALL SELECT 6 UNION ALL SELECT 7 UNION ALL SELECT 8 UNION ALL SELECT 9) units
WHERE tens.n * 10 + units.n < 48;

SET @index_ddl = IF(
    EXISTS (SELECT 1 FROM information_schema.STATISTICS
            WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'orders' AND INDEX_NAME = 'idx_appointment_status'),
    'SELECT 1',
    'CREATE INDEX idx_appointment_status ON orders (appointment_time, status)'
);
PREPARE apply_index FROM @index_ddl;
EXECUTE apply_index;
DEALLOCATE PREPARE apply_index;

USE pet_seckill;

CREATE TABLE IF NOT EXISTS undo_log (
    branch_id BIGINT NOT NULL,
    xid VARCHAR(128) NOT NULL,
    context VARCHAR(128) NOT NULL,
    rollback_info LONGBLOB NOT NULL,
    log_status INT NOT NULL,
    log_created DATETIME(6) NOT NULL,
    log_modified DATETIME(6) NOT NULL,
    UNIQUE KEY ux_undo_log (xid, branch_id)
) ENGINE=InnoDB;
