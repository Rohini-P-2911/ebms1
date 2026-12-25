package com.ebms;

import org.springframework.boot.CommandLineRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/**
 * Creates / upgrades the MySQL tables on start-up. Safe to run on a database created by an
 * older version of this project: missing columns are added and old bills are converted.
 */
@Component
public class Schema implements CommandLineRunner {
    private final JdbcTemplate db;

    public Schema(JdbcTemplate db) { this.db = db; }

    @Override
    public void run(String... args) {
        // base tables (same layout as the first version, so upgrades and fresh installs follow one path)
        db.execute("CREATE TABLE IF NOT EXISTS users(id BIGINT AUTO_INCREMENT PRIMARY KEY, customer_id VARCHAR(20) UNIQUE, "
                + "username VARCHAR(80) UNIQUE NOT NULL, password VARCHAR(100) NOT NULL, name VARCHAR(120) NOT NULL, "
                + "role VARCHAR(20) NOT NULL, monthly_limit INT DEFAULT 300)");
        db.execute("CREATE TABLE IF NOT EXISTS readings(id BIGINT AUTO_INCREMENT PRIMARY KEY, customer_id VARCHAR(20) NOT NULL, "
                + "bill_month INT NOT NULL, bill_year INT NOT NULL, previous_reading INT NOT NULL, current_reading INT NOT NULL, "
                + "units INT NOT NULL, amount DECIMAL(12,2) NOT NULL, status VARCHAR(20) DEFAULT 'UNPAID', "
                + "UNIQUE KEY uniq_bill(customer_id,bill_month,bill_year))");
        db.execute("CREATE TABLE IF NOT EXISTS payments(id BIGINT AUTO_INCREMENT PRIMARY KEY, reading_id BIGINT NOT NULL, "
                + "transaction_id VARCHAR(40) UNIQUE NOT NULL, method VARCHAR(30), paid_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP)");
        db.execute("CREATE TABLE IF NOT EXISTS settings(skey VARCHAR(40) PRIMARY KEY, svalue VARCHAR(100) NOT NULL)");

        // customer: contact details + own free units and extra-unit rate
        col("users", "phone", "VARCHAR(15) NULL");
        col("users", "address", "VARCHAR(255) NULL");
        col("users", "free_units", "INT NOT NULL DEFAULT 200");
        col("users", "extra_rate", "DECIMAL(8,2) NOT NULL DEFAULT 5.00");
        // bill: snapshot of the rules used + due date + final amounts
        col("readings", "free_units", "INT NOT NULL DEFAULT 200");
        col("readings", "extra_units", "INT NOT NULL DEFAULT 0");
        col("readings", "extra_rate", "DECIMAL(8,2) NOT NULL DEFAULT 5.00");
        col("readings", "gst_percent", "DECIMAL(5,2) NOT NULL DEFAULT 18");
        col("readings", "fine_type", "VARCHAR(10) NOT NULL DEFAULT 'FIXED'");
        col("readings", "fine_value", "DECIMAL(10,2) NOT NULL DEFAULT 50");
        col("readings", "bill_date", "DATE NULL");
        col("readings", "due_date", "DATE NULL");
        col("readings", "fine_amount", "DECIMAL(12,2) NOT NULL DEFAULT 0");
        col("readings", "gst_amount", "DECIMAL(12,2) NOT NULL DEFAULT 0");
        col("readings", "total_amount", "DECIMAL(12,2) NULL");
        col("payments", "amount_paid", "DECIMAL(12,2) NOT NULL DEFAULT 0");

        for (Map.Entry<String, String> e : Billing.DEFAULT_SETTINGS.entrySet()) {
            Integer n = db.queryForObject("SELECT COUNT(*) FROM settings WHERE skey=?", Integer.class, e.getKey());
            if (n == null || n == 0) db.update("INSERT INTO settings(skey,svalue) VALUES(?,?)", e.getKey(), e.getValue());
        }

        upgradeOldBills();

        Integer admins = db.queryForObject("SELECT COUNT(*) FROM users WHERE username='admin'", Integer.class);
        if (admins == null || admins == 0) {
            String first = System.getenv("ADMIN_PASSWORD");              // set this in the cloud so the public site is safe from day one
            if (first == null || first.length() < 6) first = "admin123";
            db.update("INSERT INTO users(customer_id,username,password,name,role,monthly_limit) VALUES(NULL,'admin',?,'Administrator','ADMIN',300)",
                    new BCryptPasswordEncoder().encode(first));
        }
    }

    private void col(String table, String name, String ddl) {
        Integer n = db.queryForObject("SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE() "
                + "AND TABLE_NAME=? AND COLUMN_NAME=?", Integer.class, table, name);
        if (n == null || n == 0) db.execute("ALTER TABLE " + table + " ADD COLUMN " + name + " " + ddl);
    }

    /** Bills created by the first version have no due date: give them one and re-price unpaid ones. */
    private void upgradeOldBills() {
        List<Object[]> old = db.query("SELECT r.id, r.units, r.status, r.amount, r.bill_month, r.bill_year, u.free_units, u.extra_rate "
                        + "FROM readings r JOIN users u ON u.customer_id=r.customer_id WHERE r.due_date IS NULL",
                (rs, i) -> new Object[]{rs.getLong(1), rs.getInt(2), rs.getString(3), rs.getBigDecimal(4),
                        rs.getInt(5), rs.getInt(6), rs.getInt(7), rs.getBigDecimal(8)});
        for (Object[] o : old) {
            long id = (Long) o[0];
            int units = (Integer) o[1];
            String status = String.valueOf(o[2]);
            BigDecimal amount = (BigDecimal) o[3];
            LocalDate billDate = LocalDate.of((Integer) o[5], (Integer) o[4], 1);
            java.sql.Date bd = java.sql.Date.valueOf(billDate), dd = java.sql.Date.valueOf(billDate.plusDays(14));
            if ("PAID".equals(status)) {      // keep what was really paid
                db.update("UPDATE readings SET bill_date=?, due_date=?, total_amount=?, fine_amount=0, gst_amount=0 WHERE id=?",
                        bd, dd, amount, id);
            } else {
                int free = (Integer) o[6];
                BigDecimal rate = (BigDecimal) o[7];
                BigDecimal electricity = Billing.electricity(units, free, rate);
                db.update("UPDATE readings SET bill_date=?, due_date=?, free_units=?, extra_units=?, extra_rate=?, amount=?, status=? WHERE id=?",
                        bd, dd, free, Billing.extraUnits(units, free), rate, electricity,
                        electricity.signum() == 0 ? "FREE" : "UNPAID", id);
            }
        }
    }
}
