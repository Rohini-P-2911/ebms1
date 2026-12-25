# Electricity Bill Management System (EBMS)

HTML + CSS + JavaScript (frontend) | Java 17 + Spring Boot 3.2.5 (backend) | MySQL | VS Code | http://localhost:8080

## Run in VS Code
1. Install JDK 17+, Maven, MySQL (MySQL must be running). In VS Code install "Extension Pack for Java".
2. File > Open Folder > choose THIS folder (the one that contains pom.xml).
3. Open `src/main/resources/application.properties` and type your MySQL password in `spring.datasource.password=`.
   The database `ebms` and all tables are created automatically. An older database from the previous version is upgraded automatically.
4. In the VS Code terminal run:  `mvn spring-boot:run`
5. Open http://localhost:8080

## Login
- Admin login: `admin` / `admin123`
- Customer login: Admin creates the customer (Customers page). The customer gets a unique ID (EB1001, EB1002 ...) and logs in with that ID + the password Admin typed.

## What each login does
Customer: My bill & pay (current units, bill, due date, fine, GST, total payable), Pay Now (demo UPI/Card/Net Banking),
Transaction ID + printable receipt, previous bill history, profile, monthly analysis, alerts, change password, logout. Only their own bills are visible.

Admin: dashboard (customers, bills, paid, unpaid, free, overdue, fine collection, GST collection, revenue, pending, monthly chart),
customer management (add / edit / reset password / delete, per-customer free units and extra unit rate and usage limit),
new reading + generate bill, payment tracking (paid / unpaid / overdue / free), individual customer bill details,
monthly analysis (any year), alerts, settings. Admin has no Pay Now (the server blocks it).

## Billing rules (Billing.java)
- Free units (default 200). Only EXTRA units are charged: 250 units -> 50 extra, 300 units -> 100 extra. Up to 200 units = Rs.0 (FREE).
- Electricity charge = extra units x extra unit rate (default Rs.5.00, changeable per customer and in Settings).
- Due date = bill date + due days (default 14: bill 1 Dec, last date 15 Dec). From 16 Dec a late fine is added (fixed Rs.50 by default, or a % of the bill).
- GST (default 18%, demo) is calculated on electricity + fine.
- Total payable = electricity + fine + GST. Example: 250 + 50 + 54 = Rs.354.
- ALREADY PAID protection: a paid bill can never be paid or regenerated again (checked in the database update itself).
- Free bills (Rs.0) are shown as FREE and the customer can confirm them once; after that they show PAID.
- Usage alert: when units are above the customer's monthly usage limit an alert shows (admin + customer); overdue bills also raise an alert.

## Notes
- Payment is a demo only: no real money moves and no card details are collected.
- Settings changes (rate, GST, due days, fine) apply to bills generated after saving; a generated bill keeps its own rate, GST % and fine rule.
- Fine and GST of an unpaid bill are calculated live from today's date and are frozen into the bill when it is paid.

## Put it online (public link) - Railway
1. Upload this folder to a GitHub repository (GitHub > New repository > "uploading an existing file").
2. railway.com > login with GitHub > New Project > Deploy from GitHub repo > pick the repository (it finds the Dockerfile).
3. In the same project: + New > Database > MySQL.
4. Open the app service > Variables > add (change MySQL if your database service has another name):
   DB_HOST=${{MySQL.MYSQLHOST}}   DB_PORT=${{MySQL.MYSQLPORT}}   DB_NAME=${{MySQL.MYSQLDATABASE}}
   DB_USER=${{MySQL.MYSQLUSER}}   DB_PASSWORD=${{MySQL.MYSQLPASSWORD}}   ADMIN_PASSWORD=<your own strong password>
5. Settings > Networking > Generate Domain. Open the link and login as admin with ADMIN_PASSWORD.
(ADMIN_PASSWORD only works the first time the database is created. Later change it in Settings > Change admin password.)
