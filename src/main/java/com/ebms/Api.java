package com.ebms;

import jakarta.servlet.http.HttpSession;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.security.SecureRandom;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.*;

/** All REST endpoints (/api/...). Billing maths lives in {@link Billing}. */
@RestController
@RequestMapping("/api")
public class Api {
    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private static final Set<String> METHODS = Set.of("UPI", "CARD", "NETBANKING");
    private static final SecureRandom RND = new SecureRandom();

    private final JdbcTemplate db;
    private final BCryptPasswordEncoder encoder = new BCryptPasswordEncoder();

    public Api(JdbcTemplate db) { this.db = db; }

    // ====================================================================== session / roles
    record Me(String role, String customerId, String username, String name) implements java.io.Serializable {
        boolean admin() { return "ADMIN".equals(role); }
    }

    private Me me(HttpSession s) {
        Object u = s.getAttribute("user");
        if (u instanceof Me m) return m;
        throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Please login");
    }

    private Me admin(HttpSession s) {
        Me m = me(s);
        if (!m.admin()) throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Admin only");
        return m;
    }

    private static ResponseStatusException bad(String msg) { return new ResponseStatusException(HttpStatus.BAD_REQUEST, msg); }
    private static ResponseStatusException status(HttpStatus st, String msg) { return new ResponseStatusException(st, msg); }

    // ====================================================================== input helpers
    private static String str(Map<String, Object> b, String k) {
        Object v = b.get(k);
        return v == null ? "" : String.valueOf(v).trim();
    }

    private static boolean blank(Map<String, Object> b, String k) { return str(b, k).isEmpty(); }

    private static int intOf(Object v, String label, int min, int max) {
        try {
            if (v == null || String.valueOf(v).isBlank()) throw bad(label + " is required");
            BigDecimal d = new BigDecimal(String.valueOf(v).trim());
            if (d.stripTrailingZeros().scale() > 0) throw bad(label + " must be a whole number");
            int n = d.intValueExact();
            if (n < min || n > max) throw bad(label + " must be between " + min + " and " + max);
            return n;
        } catch (NumberFormatException | ArithmeticException e) {
            throw bad(label + " must be a valid number");
        }
    }

    private static BigDecimal decOf(Object v, String label, int min, int max) {
        try {
            if (v == null || String.valueOf(v).isBlank()) throw bad(label + " is required");
            BigDecimal d = new BigDecimal(String.valueOf(v).trim()).setScale(2, java.math.RoundingMode.HALF_UP);
            if (d.compareTo(BigDecimal.valueOf(min)) < 0 || d.compareTo(BigDecimal.valueOf(max)) > 0)
                throw bad(label + " must be between " + min + " and " + max);
            return d;
        } catch (NumberFormatException e) {
            throw bad(label + " must be a valid number");
        }
    }

    // ====================================================================== login / logout / profile
    @PostMapping("/login")
    public Map<String, Object> login(@RequestBody Map<String, String> b, HttpSession s) {
        String id = b.getOrDefault("username", "").trim();
        String pw = b.getOrDefault("password", "");
        String role = b.getOrDefault("role", "").trim().toUpperCase();
        if (id.isEmpty() || pw.isEmpty()) throw bad("Enter your ID and password");
        List<String[]> rows = db.query(
                "SELECT customer_id, username, password, name, role FROM users WHERE UPPER(username)=UPPER(?) OR UPPER(customer_id)=UPPER(?)",
                (rs, i) -> new String[]{rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5)}, id, id);
        if (rows.isEmpty() || !encoder.matches(pw, rows.get(0)[2]))
            throw status(HttpStatus.UNAUTHORIZED, "Invalid ID or password");
        String[] u = rows.get(0);
        if (!role.equals(u[4])) throw status(HttpStatus.FORBIDDEN, "Please use the correct Admin or Customer login");
        s.setAttribute("user", new Me(u[4], u[0], u[1], u[3]));
        s.setMaxInactiveInterval(60 * 60);
        return profile(new Me(u[4], u[0], u[1], u[3]));
    }

    @PostMapping("/logout")
    public Map<String, String> logout(HttpSession s) {
        s.invalidate();
        return Map.of("message", "Logged out");
    }

    @GetMapping("/me")
    public Map<String, Object> myProfile(HttpSession s) { return profile(me(s)); }

    private Map<String, Object> profile(Me m) {
        if (m.admin()) {
            Map<String, Object> a = new LinkedHashMap<>();
            a.put("role", "ADMIN");
            a.put("username", m.username());
            a.put("name", m.name());
            return a;
        }
        Map<String, Object> c = customerMap(m.customerId());
        c.put("role", "CUSTOMER");
        return c;
    }

    @PostMapping("/me/password")
    public Map<String, String> changePassword(@RequestBody Map<String, String> b, HttpSession s) {
        Me m = me(s);
        String oldPw = b.getOrDefault("oldPassword", ""), newPw = b.getOrDefault("newPassword", "");
        List<String> cur = db.query("SELECT password FROM users WHERE username=?", (rs, i) -> rs.getString(1), m.username());
        if (cur.isEmpty() || !encoder.matches(oldPw, cur.get(0))) throw bad("Current password is wrong");
        if (newPw.length() < 6) throw bad("New password must be at least 6 characters");
        db.update("UPDATE users SET password=? WHERE username=?", encoder.encode(newPw), m.username());
        return Map.of("message", "Password changed");
    }

    // ====================================================================== settings
    record Cfg(int freeUnits, BigDecimal extraRate, BigDecimal gstPercent, int billingDay, int dueDays,
               String fineType, BigDecimal fineValue) {}

    private Cfg cfg() {
        Map<String, String> m = new HashMap<>(Billing.DEFAULT_SETTINGS);
        db.query("SELECT skey, svalue FROM settings", (rs, i) -> { m.put(rs.getString(1), rs.getString(2)); return 0; });
        return new Cfg(Integer.parseInt(m.get("free_units")), new BigDecimal(m.get("extra_rate")),
                new BigDecimal(m.get("gst_percent")), Integer.parseInt(m.get("billing_day")),
                Integer.parseInt(m.get("due_days")), m.get("fine_type"), new BigDecimal(m.get("fine_value")));
    }

    private Map<String, Object> cfgMap(Cfg c) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("freeUnits", c.freeUnits());
        m.put("extraRate", c.extraRate());
        m.put("gstPercent", c.gstPercent());
        m.put("billingDay", c.billingDay());
        m.put("dueDays", c.dueDays());
        m.put("fineType", c.fineType());
        m.put("fineValue", c.fineValue());
        return m;
    }

    @GetMapping("/settings")
    public Map<String, Object> settings(HttpSession s) { me(s); return cfgMap(cfg()); }

    @PutMapping("/settings")
    public Map<String, Object> saveSettings(@RequestBody Map<String, Object> b, HttpSession s) {
        admin(s);
        String fineType = str(b, "fineType").toUpperCase();
        if (!fineType.equals("FIXED") && !fineType.equals("PERCENT")) throw bad("Fine type must be FIXED or PERCENT");
        int freeUnits = intOf(b.get("freeUnits"), "Free unit limit", 0, 100000);
        BigDecimal rate = decOf(b.get("extraRate"), "Extra unit rate", 0, 1000);
        BigDecimal gst = decOf(b.get("gstPercent"), "GST percentage", 0, 100);
        int billingDay = intOf(b.get("billingDay"), "Billing day", 1, 28);
        int dueDays = intOf(b.get("dueDays"), "Due days", 0, 90);
        BigDecimal fine = decOf(b.get("fineValue"), "Late fine", 0, fineType.equals("PERCENT") ? 100 : 100000);
        put("free_units", String.valueOf(freeUnits));
        put("extra_rate", rate.toPlainString());
        put("gst_percent", gst.toPlainString());
        put("billing_day", String.valueOf(billingDay));
        put("due_days", String.valueOf(dueDays));
        put("fine_type", fineType);
        put("fine_value", fine.toPlainString());
        return cfgMap(cfg());
    }

    private void put(String key, String value) {
        int n = db.update("UPDATE settings SET svalue=? WHERE skey=?", value, key);
        if (n == 0) db.update("INSERT INTO settings(skey,svalue) VALUES(?,?)", key, value);
    }

    // ====================================================================== customers (admin)
    private static final String CUST_SQL =
            "SELECT u.customer_id, u.username, u.name, u.phone, u.address, COALESCE(u.monthly_limit,300), u.free_units, u.extra_rate, "
            + "(SELECT COUNT(*) FROM readings r WHERE r.customer_id=u.customer_id), "
            + "(SELECT COUNT(*) FROM readings r WHERE r.customer_id=u.customer_id AND r.status='UNPAID') "
            + "FROM users u WHERE u.role='CUSTOMER'";

    private static Map<String, Object> mapCustomer(ResultSet rs, int i) throws SQLException {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("customerId", rs.getString(1));
        m.put("username", rs.getString(2));
        m.put("name", rs.getString(3));
        m.put("phone", rs.getString(4) == null ? "" : rs.getString(4));
        m.put("address", rs.getString(5) == null ? "" : rs.getString(5));
        m.put("monthlyLimit", rs.getInt(6));
        m.put("freeUnits", rs.getInt(7));
        m.put("extraRate", rs.getBigDecimal(8));
        m.put("billCount", rs.getInt(9));
        m.put("unpaidCount", rs.getInt(10));
        return m;
    }

    private Map<String, Object> customerMap(String id) {
        List<Map<String, Object>> rows = db.query(CUST_SQL + " AND u.customer_id=?", Api::mapCustomer, id);
        if (rows.isEmpty()) throw status(HttpStatus.NOT_FOUND, "Customer ID " + id + " not found");
        return rows.get(0);
    }

    @GetMapping("/customers")
    public List<Map<String, Object>> customers(HttpSession s) {
        admin(s);
        return db.query(CUST_SQL + " ORDER BY u.id DESC", Api::mapCustomer);
    }

    @GetMapping("/customers/{id}")
    public Map<String, Object> customer(@PathVariable String id, HttpSession s) {
        admin(s);
        return customerMap(id.toUpperCase());
    }

    @PostMapping("/customers")
    public synchronized Map<String, Object> addCustomer(@RequestBody Map<String, Object> b, HttpSession s) {
        admin(s);
        Cfg c = cfg();
        String name = str(b, "name"), phone = str(b, "phone"), address = str(b, "address"), pw = str(b, "password");
        if (name.length() < 2) throw bad("Enter the customer name");
        if (!phone.isEmpty() && !phone.matches("\\d{10}")) throw bad("Phone number must be 10 digits");
        if (pw.length() < 6) throw bad("Password must be at least 6 characters");
        int limit = blank(b, "monthlyLimit") ? 300 : intOf(b.get("monthlyLimit"), "Monthly usage limit", 1, 100000);
        int free = blank(b, "freeUnits") ? c.freeUnits() : intOf(b.get("freeUnits"), "Free units", 0, 100000);
        BigDecimal rate = blank(b, "extraRate") ? c.extraRate() : decOf(b.get("extraRate"), "Extra unit rate", 0, 1000);
        Integer last = db.queryForObject(
                "SELECT COALESCE(MAX(CAST(SUBSTRING(customer_id,3) AS UNSIGNED)),1000) FROM users WHERE customer_id LIKE 'EB%'", Integer.class);
        String customerId = "EB" + ((last == null ? 1000 : last) + 1);
        db.update("INSERT INTO users(customer_id,username,password,name,role,monthly_limit,phone,address,free_units,extra_rate) "
                        + "VALUES(?,?,?,?,'CUSTOMER',?,?,?,?,?)",
                customerId, customerId, encoder.encode(pw), name, limit, phone, address, free, rate);
        return customerMap(customerId);
    }

    @PutMapping("/customers/{id}")
    public Map<String, Object> updateCustomer(@PathVariable String id, @RequestBody Map<String, Object> b, HttpSession s) {
        admin(s);
        String cid = id.toUpperCase();
        customerMap(cid);
        String name = str(b, "name"), phone = str(b, "phone");
        if (name.length() < 2) throw bad("Enter the customer name");
        if (!phone.isEmpty() && !phone.matches("\\d{10}")) throw bad("Phone number must be 10 digits");
        int limit = intOf(b.get("monthlyLimit"), "Monthly usage limit", 1, 100000);
        int free = intOf(b.get("freeUnits"), "Free units", 0, 100000);
        BigDecimal rate = decOf(b.get("extraRate"), "Extra unit rate", 0, 1000);
        db.update("UPDATE users SET name=?, phone=?, address=?, monthly_limit=?, free_units=?, extra_rate=? WHERE customer_id=? AND role='CUSTOMER'",
                name, phone, str(b, "address"), limit, free, rate, cid);
        return customerMap(cid);
    }

    @PostMapping("/customers/{id}/password")
    public Map<String, String> resetPassword(@PathVariable String id, @RequestBody Map<String, String> b, HttpSession s) {
        admin(s);
        String cid = id.toUpperCase();
        customerMap(cid);
        String pw = b.getOrDefault("password", "");
        if (pw.length() < 6) throw bad("Password must be at least 6 characters");
        db.update("UPDATE users SET password=? WHERE customer_id=? AND role='CUSTOMER'", encoder.encode(pw), cid);
        return Map.of("message", "Password updated for " + cid);
    }

    @DeleteMapping("/customers/{id}")
    public Map<String, String> deleteCustomer(@PathVariable String id, HttpSession s) {
        admin(s);
        String cid = id.toUpperCase();
        customerMap(cid);
        db.update("DELETE FROM payments WHERE reading_id IN (SELECT id FROM readings WHERE customer_id=?)", cid);
        db.update("DELETE FROM readings WHERE customer_id=?", cid);
        db.update("DELETE FROM users WHERE customer_id=? AND role='CUSTOMER'", cid);
        return Map.of("message", "Customer " + cid + " deleted");
    }

    // ====================================================================== bills
    record BillRow(long id, String customerId, String customerName, int monthlyLimit, int month, int year, int units,
                   int freeUnits, int extraUnits, BigDecimal extraRate, BigDecimal electricity, BigDecimal gstPercent,
                   String fineType, BigDecimal fineValue, LocalDate billDate, LocalDate dueDate, String status,
                   BigDecimal fineAmount, BigDecimal gstAmount, BigDecimal totalAmount,
                   String transactionId, String method, LocalDateTime paidAt) {}

    private static final String BILL_SQL =
            "SELECT r.id, r.customer_id, u.name, COALESCE(u.monthly_limit,300), r.bill_month, r.bill_year, r.units, r.free_units, "
            + "r.extra_units, r.extra_rate, r.amount, r.gst_percent, r.fine_type, r.fine_value, r.bill_date, r.due_date, r.status, "
            + "r.fine_amount, r.gst_amount, r.total_amount, p.transaction_id, p.method, p.paid_at "
            + "FROM readings r JOIN users u ON u.customer_id=r.customer_id LEFT JOIN payments p ON p.reading_id=r.id";

    private static BillRow mapBill(ResultSet rs, int i) throws SQLException {
        java.sql.Date bd = rs.getDate(15), dd = rs.getDate(16);
        Timestamp pa = rs.getTimestamp(23);
        return new BillRow(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getInt(4), rs.getInt(5), rs.getInt(6),
                rs.getInt(7), rs.getInt(8), rs.getInt(9), rs.getBigDecimal(10), rs.getBigDecimal(11), rs.getBigDecimal(12),
                rs.getString(13), rs.getBigDecimal(14), bd == null ? null : bd.toLocalDate(), dd == null ? null : dd.toLocalDate(),
                rs.getString(17), rs.getBigDecimal(18), rs.getBigDecimal(19), rs.getBigDecimal(20), rs.getString(21),
                rs.getString(22), pa == null ? null : pa.toLocalDateTime());
    }

    private BillRow billRow(long id) {
        List<BillRow> rows = db.query(BILL_SQL + " WHERE r.id=?", Api::mapBill, id);
        if (rows.isEmpty()) throw status(HttpStatus.NOT_FOUND, "Bill not found");
        return rows.get(0);
    }

    private static LocalDate today() { return LocalDate.now(IST); }

    /** Amounts as they stand today: frozen for a paid bill, live (fine + GST) for an unpaid one. */
    private Billing.Amounts amountsOf(BillRow b) {
        if ("PAID".equals(b.status())) {
            BigDecimal total = b.totalAmount() != null ? b.totalAmount() : b.electricity().add(b.fineAmount()).add(b.gstAmount());
            return new Billing.Amounts(b.electricity(), b.fineAmount(), b.gstAmount(), total, false, 0);
        }
        return Billing.amounts(b.electricity(), b.gstPercent(), b.dueDate(), today(), b.fineType(), b.fineValue());
    }

    private Map<String, Object> view(BillRow b) {
        boolean paid = "PAID".equals(b.status());
        Billing.Amounts a = amountsOf(b);
        boolean free = b.electricity().signum() == 0;
        String display = paid ? "PAID" : free ? "FREE" : a.overdue() ? "OVERDUE" : "UNPAID";
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", b.id());
        m.put("customerId", b.customerId());
        m.put("customerName", b.customerName());
        m.put("month", b.month());
        m.put("year", b.year());
        m.put("units", b.units());
        m.put("freeUnits", b.freeUnits());
        m.put("extraUnits", b.extraUnits());
        m.put("extraRate", b.extraRate());
        m.put("electricity", a.electricity());
        m.put("fine", a.fine());
        m.put("gstPercent", b.gstPercent());
        m.put("gst", a.gst());
        m.put("total", a.total());
        m.put("billDate", b.billDate() == null ? null : b.billDate().toString());
        m.put("dueDate", b.dueDate() == null ? null : b.dueDate().toString());
        m.put("status", display);
        m.put("free", free);
        m.put("overdue", a.overdue());
        m.put("daysOverdue", a.daysOverdue());
        m.put("fineType", b.fineType());
        m.put("fineValue", b.fineValue());
        m.put("monthlyLimit", b.monthlyLimit());
        m.put("overLimit", b.units() > b.monthlyLimit());
        m.put("transactionId", b.transactionId());
        m.put("method", b.method());
        m.put("paidAt", b.paidAt() == null ? null : b.paidAt().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")));
        return m;
    }

    @GetMapping("/bills")
    public List<Map<String, Object>> bills(@RequestParam(required = false) String customerId,
                                           @RequestParam(required = false) Integer year,
                                           @RequestParam(required = false) String status,
                                           @RequestParam(required = false) String q,
                                           HttpSession s) {
        Me u = me(s);
        StringBuilder sql = new StringBuilder(BILL_SQL + " WHERE 1=1");
        List<Object> args = new ArrayList<>();
        String cid = u.admin() ? (customerId == null ? "" : customerId.trim().toUpperCase()) : u.customerId();   // a customer only ever sees own bills
        if (!cid.isEmpty()) { sql.append(" AND r.customer_id=?"); args.add(cid); }
        if (year != null) { sql.append(" AND r.bill_year=?"); args.add(year); }
        if (u.admin() && q != null && !q.isBlank()) {
            sql.append(" AND (r.customer_id LIKE ? OR u.name LIKE ?)");
            args.add("%" + q.trim() + "%");
            args.add("%" + q.trim() + "%");
        }
        sql.append(" ORDER BY r.bill_year DESC, r.bill_month DESC, u.name");
        List<Map<String, Object>> out = new ArrayList<>();
        String want = status == null ? "" : status.trim().toUpperCase();
        for (BillRow b : db.query(sql.toString(), Api::mapBill, args.toArray())) {
            Map<String, Object> v = view(b);
            String st = String.valueOf(v.get("status"));
            boolean keep = want.isEmpty()
                    || want.equals(st)
                    || (want.equals("PENDING") && (st.equals("UNPAID") || st.equals("OVERDUE")))   // unpaid incl. overdue
                    || (want.equals("FREE") && Boolean.TRUE.equals(v.get("free")));                // free bills, confirmed or not
            if (keep) out.add(v);
        }
        return out;
    }

    @GetMapping("/bills/{id}")
    public Map<String, Object> oneBill(@PathVariable long id, HttpSession s) {
        Me u = me(s);
        BillRow b = billRow(id);
        if (!u.admin() && !Objects.equals(u.customerId(), b.customerId())) throw status(HttpStatus.FORBIDDEN, "Not your bill");
        return view(b);
    }

    // ---------------------------------------------------------------------- admin: new reading -> generate bill
    @PostMapping("/readings")
    public Map<String, Object> generate(@RequestBody Map<String, Object> b, HttpSession s) {
        admin(s);
        String cid = str(b, "customerId").toUpperCase();
        int month = intOf(b.get("month"), "Month", 1, 12);
        int year = intOf(b.get("year"), "Year", 2000, 2100);
        int units = intOf(b.get("units"), "Units used", 0, 1_000_000);
        Map<String, Object> cust = customerMap(cid);
        Cfg c = cfg();
        int free = (Integer) cust.get("freeUnits");
        BigDecimal rate = (BigDecimal) cust.get("extraRate");

        LocalDate billDate;
        try {
            billDate = blank(b, "billDate") ? LocalDate.of(year, month, c.billingDay()) : LocalDate.parse(str(b, "billDate"));
        } catch (DateTimeParseException e) {
            throw bad("Enter a valid bill date");
        }
        LocalDate due = billDate.plusDays(c.dueDays());
        int extra = Billing.extraUnits(units, free);
        BigDecimal electricity = Billing.electricity(units, free, rate);
        String st = electricity.signum() == 0 ? "FREE" : "UNPAID";

        List<String> existing = db.query("SELECT status FROM readings WHERE customer_id=? AND bill_month=? AND bill_year=?",
                (rs, i) -> rs.getString(1), cid, month, year);
        if (!existing.isEmpty() && "PAID".equals(existing.get(0)))
            throw status(HttpStatus.CONFLICT, "ALREADY PAID - the bill for this month is paid and cannot be changed");

        // running meter: this month's reading continues from the previous bill
        List<Integer> prevList = db.query("SELECT current_reading FROM readings WHERE customer_id=? AND (bill_year*12+bill_month) < ? "
                        + "ORDER BY bill_year DESC, bill_month DESC LIMIT 1", (rs, i) -> rs.getInt(1), cid, year * 12 + month);
        int prev = prevList.isEmpty() ? 0 : prevList.get(0);

        java.sql.Date bd = java.sql.Date.valueOf(billDate), dd = java.sql.Date.valueOf(due);
        if (existing.isEmpty()) {
            db.update("INSERT INTO readings(customer_id,bill_month,bill_year,previous_reading,current_reading,units,free_units,extra_units,"
                            + "extra_rate,amount,gst_percent,fine_type,fine_value,bill_date,due_date,status,fine_amount,gst_amount,total_amount) "
                            + "VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,0,0,NULL)",
                    cid, month, year, prev, prev + units, units, free, extra, rate, electricity,
                    c.gstPercent(), c.fineType(), c.fineValue(), bd, dd, st);
        } else {   // unpaid / free bill for the same month: correct it
            db.update("UPDATE readings SET previous_reading=?,current_reading=?,units=?,free_units=?,extra_units=?,extra_rate=?,amount=?,"
                            + "gst_percent=?,fine_type=?,fine_value=?,bill_date=?,due_date=?,status=?,fine_amount=0,gst_amount=0,total_amount=NULL "
                            + "WHERE customer_id=? AND bill_month=? AND bill_year=?",
                    prev, prev + units, units, free, extra, rate, electricity, c.gstPercent(), c.fineType(), c.fineValue(),
                    bd, dd, st, cid, month, year);
        }
        List<Long> ids = db.query("SELECT id FROM readings WHERE customer_id=? AND bill_month=? AND bill_year=?",
                (rs, i) -> rs.getLong(1), cid, month, year);
        Map<String, Object> bill = view(billRow(ids.get(0)));
        boolean over = units > (Integer) cust.get("monthlyLimit");
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("bill", bill);
        out.put("overLimit", over);
        out.put("replaced", !existing.isEmpty());
        out.put("message", over ? "Bill generated. ALERT: monthly usage limit exceeded" : "Bill generated successfully");
        return out;
    }

    // ---------------------------------------------------------------------- customer: Pay Now (demo payment)
    @PostMapping("/pay/{id}")
    public Map<String, Object> pay(@PathVariable long id, @RequestBody Map<String, String> b, HttpSession s) {
        Me u = me(s);
        if (u.admin()) throw status(HttpStatus.FORBIDDEN, "Admin cannot pay bills. Only the customer can pay their own bill.");
        BillRow r = billRow(id);
        if (!Objects.equals(u.customerId(), r.customerId())) throw status(HttpStatus.FORBIDDEN, "Not your bill");
        if ("PAID".equals(r.status())) throw status(HttpStatus.CONFLICT, "ALREADY PAID");
        String method = b.getOrDefault("method", "UPI").trim().toUpperCase();
        if (!METHODS.contains(method)) throw bad("Choose UPI, Card or Net Banking");

        Billing.Amounts a = amountsOf(r);   // fine + GST as of today, frozen into the bill now
        // single guarded UPDATE: a second click / second tab cannot pay the same bill twice
        int n = db.update("UPDATE readings SET status='PAID', fine_amount=?, gst_amount=?, total_amount=? WHERE id=? AND status<>'PAID'",
                a.fine(), a.gst(), a.total(), id);
        if (n == 0) throw status(HttpStatus.CONFLICT, "ALREADY PAID");
        String txn = "EBMS" + LocalDate.now(IST).format(DateTimeFormatter.BASIC_ISO_DATE) + String.format("%06X", RND.nextInt(0x1000000));
        db.update("INSERT INTO payments(reading_id,transaction_id,method,amount_paid) VALUES(?,?,?,?)",
                id, txn, a.total().signum() == 0 ? "FREE" : method, a.total());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("message", "Payment successful");
        out.put("transactionId", txn);
        out.put("bill", view(billRow(id)));
        return out;
    }

    // ====================================================================== admin dashboard
    private BigDecimal sum(String sql, Object... args) {
        BigDecimal v = db.queryForObject(sql, BigDecimal.class, args);
        return v == null ? BigDecimal.ZERO : v;
    }

    private long count(String sql, Object... args) {
        Long v = db.queryForObject(sql, Long.class, args);
        return v == null ? 0 : v;
    }

    @GetMapping("/dashboard")
    public Map<String, Object> dashboard(@RequestParam(required = false) Integer year, HttpSession s) {
        admin(s);
        int y = year == null ? today().getYear() : year;
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("customers", count("SELECT COUNT(*) FROM users WHERE role='CUSTOMER'"));
        m.put("totalBills", count("SELECT COUNT(*) FROM readings"));
        m.put("paidBills", count("SELECT COUNT(*) FROM readings WHERE status='PAID'"));
        m.put("unpaidBills", count("SELECT COUNT(*) FROM readings WHERE status='UNPAID'"));
        m.put("freeBills", count("SELECT COUNT(*) FROM readings WHERE amount=0"));
        m.put("overdueBills", count("SELECT COUNT(*) FROM readings WHERE status='UNPAID' AND due_date < ?", java.sql.Date.valueOf(today())));
        m.put("fineCollection", sum("SELECT COALESCE(SUM(fine_amount),0) FROM readings WHERE status='PAID'"));
        m.put("gstCollection", sum("SELECT COALESCE(SUM(gst_amount),0) FROM readings WHERE status='PAID'"));
        m.put("revenue", sum("SELECT COALESCE(SUM(total_amount),0) FROM readings WHERE status='PAID'"));

        BigDecimal pending = BigDecimal.ZERO;
        List<Map<String, Object>> overdue = new ArrayList<>();
        for (BillRow b : db.query(BILL_SQL + " WHERE r.status='UNPAID' ORDER BY r.due_date", Api::mapBill)) {
            Map<String, Object> v = view(b);
            pending = pending.add((BigDecimal) v.get("total"));
            if (Boolean.TRUE.equals(v.get("overdue")) && overdue.size() < 8) overdue.add(v);
        }
        m.put("pendingAmount", pending);
        m.put("overdueList", overdue);
        List<Map<String, Object>> recent = new ArrayList<>();
        for (BillRow b : db.query(BILL_SQL + " ORDER BY r.id DESC LIMIT 8", Api::mapBill)) recent.add(view(b));
        m.put("recentBills", recent);
        m.put("year", y);
        m.put("chart", monthly(y, null));
        return m;
    }

    // ====================================================================== monthly analysis
    private List<Map<String, Object>> monthly(int year, String customerId) {
        String sql = "SELECT bill_month, SUM(units), COUNT(*), "
                + "SUM(CASE WHEN status='PAID' THEN 1 ELSE 0 END), SUM(CASE WHEN status='UNPAID' THEN 1 ELSE 0 END), "
                + "SUM(amount), SUM(CASE WHEN status='PAID' THEN fine_amount ELSE 0 END), "
                + "SUM(CASE WHEN status='PAID' THEN gst_amount ELSE 0 END), SUM(CASE WHEN status='PAID' THEN total_amount ELSE 0 END) "
                + "FROM readings WHERE bill_year=?" + (customerId == null ? "" : " AND customer_id=?") + " GROUP BY bill_month";
        Object[] args = customerId == null ? new Object[]{year} : new Object[]{year, customerId};
        Map<Integer, Map<String, Object>> byMonth = new HashMap<>();
        db.query(sql, (rs, i) -> {
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("month", rs.getInt(1));
            r.put("units", rs.getLong(2));
            r.put("bills", rs.getLong(3));
            r.put("paid", rs.getLong(4));
            r.put("unpaid", rs.getLong(5));
            r.put("billed", rs.getBigDecimal(6));
            r.put("fine", rs.getBigDecimal(7));
            r.put("gst", rs.getBigDecimal(8));
            r.put("collected", rs.getBigDecimal(9));
            byMonth.put(rs.getInt(1), r);
            return 0;
        }, args);
        List<Map<String, Object>> out = new ArrayList<>();
        for (int mo = 1; mo <= 12; mo++) {
            Map<String, Object> r = byMonth.get(mo);
            if (r == null) {
                r = new LinkedHashMap<>();
                r.put("month", mo);
                r.put("units", 0L);
                r.put("bills", 0L);
                r.put("paid", 0L);
                r.put("unpaid", 0L);
                r.put("billed", BigDecimal.ZERO);
                r.put("fine", BigDecimal.ZERO);
                r.put("gst", BigDecimal.ZERO);
                r.put("collected", BigDecimal.ZERO);
            }
            out.add(r);
        }
        return out;
    }

    @GetMapping("/analysis")
    public List<Map<String, Object>> analysis(@RequestParam int year, @RequestParam(required = false) String customerId, HttpSession s) {
        Me u = me(s);
        String cid = u.admin() ? (customerId == null || customerId.isBlank() ? null : customerId.trim().toUpperCase()) : u.customerId();
        return monthly(year, cid);
    }

    @GetMapping("/years")
    public List<Integer> years(HttpSession s) {
        me(s);
        Integer min = db.queryForObject("SELECT MIN(bill_year) FROM readings", Integer.class);
        int start = Math.min(2020, min == null ? 2020 : min);
        List<Integer> y = new ArrayList<>();
        for (int i = today().getYear() + 1; i >= start; i--) y.add(i);
        return y;
    }

    // ====================================================================== alerts
    @GetMapping("/alerts")
    public List<Map<String, Object>> alerts(HttpSession s) {
        Me u = me(s);
        String cid = u.admin() ? "" : u.customerId();
        List<Map<String, Object>> out = new ArrayList<>();
        StringBuilder sql = new StringBuilder(BILL_SQL + " WHERE 1=1");
        List<Object> args = new ArrayList<>();
        if (!cid.isEmpty()) { sql.append(" AND r.customer_id=?"); args.add(cid); }
        sql.append(" ORDER BY r.bill_year DESC, r.bill_month DESC");
        for (BillRow b : db.query(sql.toString(), Api::mapBill, args.toArray())) {
            Map<String, Object> v = view(b);
            String period = b.month() + "/" + b.year();
            if (Boolean.TRUE.equals(v.get("overLimit"))) {
                Map<String, Object> a = new LinkedHashMap<>();
                a.put("type", "USAGE");
                a.put("customerId", b.customerId());
                a.put("customerName", b.customerName());
                a.put("month", b.month());
                a.put("year", b.year());
                a.put("units", b.units());
                a.put("limit", b.monthlyLimit());
                a.put("message", "Used " + b.units() + " units, " + (b.units() - b.monthlyLimit()) + " above the monthly limit of " + b.monthlyLimit());
                out.add(a);
            }
            if (Boolean.TRUE.equals(v.get("overdue"))) {
                Map<String, Object> a = new LinkedHashMap<>();
                a.put("type", "OVERDUE");
                a.put("customerId", b.customerId());
                a.put("customerName", b.customerName());
                a.put("month", b.month());
                a.put("year", b.year());
                a.put("billId", b.id());
                a.put("total", v.get("total"));
                a.put("message", "Bill for " + period + " was due on " + v.get("dueDate") + " and is " + v.get("daysOverdue")
                        + " day(s) overdue. Late fine has been added.");
                out.add(a);
            }
        }
        return out;
    }
}
