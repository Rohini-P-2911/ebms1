'use strict';
/* EBMS front end: login (admin / customer), hash navigation, all pages. */
const $ = s => document.querySelector(s);
const MONTHS = ['Jan','Feb','Mar','Apr','May','Jun','Jul','Aug','Sep','Oct','Nov','Dec'];
const esc = s => String(s ?? '').replace(/[&<>"']/g, c => ({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[c]));
const money = n => '₹' + Number(n || 0).toLocaleString('en-IN', {minimumFractionDigits: 2, maximumFractionDigits: 2});
const monthName = m => MONTHS[Number(m) - 1] || m;
const fdate = d => { if (!d) return '—'; const [y, m, dd] = d.split('-'); return `${dd} ${MONTHS[+m - 1]} ${y}`; };
const period = b => `${monthName(b.month)} ${b.year}`;
const pill = b => `<span class="pill ${b.status.toLowerCase()}">${b.status}</span>`;
const shell = (t, sub = '') => `<div class="page-head"><div><h3>${esc(t)}</h3><p class="muted">${esc(sub)}</p></div></div>`;
const stat = (label, value, sub = '') => `<div class="stat"><p>${label}</p><strong>${value}</strong><em>${sub}</em></div>`;

let me = null, years = [], cfg = null, customersCache = [];

const ADMIN_PAGES = {dashboard:'Admin dashboard', customers:'Customer management', readings:'New reading & generate bill',
  payments:'Payment tracking', custbills:'Customer bill details', analysis:'Monthly analysis', alerts:'Alerts', settings:'Admin settings'};
const CUSTOMER_PAGES = {mybill:'My bill & pay', profile:'My profile', history:'Bill history', analysis:'Monthly analysis', alerts:'Alerts'};

/* ---------------------------------------------------------------- api / ui helpers */
async function api(path, opts = {}) {
  const r = await fetch('/api' + path, {method: opts.method || 'GET', headers: {'Content-Type': 'application/json'},
    credentials: 'same-origin', body: opts.body ? JSON.stringify(opts.body) : undefined});
  let d = {}; try { d = await r.json(); } catch {}
  if (r.status === 401 && !opts.quiet) { if (me) { me = null; showLogin(); } throw Error(d.message || 'Please login'); }
  if (!r.ok) throw Error(d.message || d.error || 'Request failed');
  return d;
}
function toast(s) { const t = $('#toast'); t.textContent = s; t.classList.add('show'); clearTimeout(toast.t); toast.t = setTimeout(() => t.classList.remove('show'), 3200); }
function openModal(html) { $('#modalBody').innerHTML = html; $('#modal').classList.remove('hidden'); }
function closeModal() { $('#modal').classList.add('hidden'); $('#modalBody').innerHTML = ''; }
$('#modal').addEventListener('click', e => { if (e.target.id === 'modal') closeModal(); });
document.addEventListener('keydown', e => { if (e.key === 'Escape') closeModal(); });
const yearOptions = sel => years.map(v => `<option ${v === sel ? 'selected' : ''}>${v}</option>`).join('');

/* ---------------------------------------------------------------- login / logout */
$('#pwEye').addEventListener('click', () => {
  const i = $('#password'), show = i.type === 'password', b = $('#pwEye');
  i.type = show ? 'text' : 'password'; b.classList.toggle('on', show);
  b.setAttribute('aria-label', show ? 'Hide password' : 'Show password'); b.title = show ? 'Hide password' : 'Show password';
});
document.querySelectorAll('.login-choice').forEach(btn => btn.addEventListener('click', () => {
  document.querySelectorAll('.login-choice').forEach(x => x.classList.toggle('active', x === btn));
  const admin = btn.dataset.role === 'ADMIN';
  $('#loginRole').value = btn.dataset.role;
  $('#loginButton').textContent = 'Login as ' + (admin ? 'Admin' : 'Customer');
  $('#loginIdLabel').textContent = admin ? 'Admin ID' : 'Customer ID';
  $('#username').placeholder = admin ? 'Enter admin ID' : 'Enter your EB ID (e.g. EB1001)';
  $('#loginHint').textContent = admin ? 'Admin access: customers, readings, bills, payments and settings.' : 'Use the unique Customer ID and password';
  $('#loginError').textContent = '';
}));
$('#loginForm').addEventListener('submit', async e => {
  e.preventDefault();
  try {
    me = await api('/login', {method: 'POST', quiet: true, body: {username: $('#username').value.trim(), password: $('#password').value, role: $('#loginRole').value}});
    await start();
  } catch (x) { me = null; $('#loginError').textContent = x.message; }
});
function showLogin() {
  $('#password').type = 'password'; $('#pwEye').classList.remove('on');
  $('#appView').classList.add('hidden'); $('#loginView').classList.remove('hidden'); closeModal();
  $('#loginForm').reset(); location.hash = ''; document.querySelector('.login-choice[data-role="CUSTOMER"]').click();
}
$('#logout').onclick = async () => { try { await api('/logout', {method: 'POST', quiet: true}); } catch {} me = null; showLogin(); };

async function start() {
  const admin = me.role === 'ADMIN';
  $('#loginView').classList.add('hidden'); $('#appView').classList.remove('hidden');
  $('#userName').textContent = me.name; $('#userRole').textContent = admin ? 'Admin' : 'Customer · ' + me.customerId;
  document.querySelector('.avatar').textContent = (me.name || 'U')[0].toUpperCase();
  document.querySelectorAll('.admin-only').forEach(x => x.style.display = admin ? '' : 'none');
  document.querySelectorAll('.customer-only').forEach(x => x.style.display = admin ? 'none' : '');
  [years, cfg] = await Promise.all([api('/years'), api('/settings')]);
  const home = admin ? '#dashboard' : '#mybill';
  if (!location.hash || location.hash === '#' || !pageInfo().valid) { if (location.hash !== home) location.hash = home; else render(); } else render();
  refreshAlertBadge();
}
(async () => { try { me = await api('/me', {quiet: true}); await start(); } catch { me = null; } })();

/* ---------------------------------------------------------------- router */
function pageInfo() {
  const [n, qs] = (location.hash.slice(1) || '').split('?');
  const pages = me && me.role === 'ADMIN' ? ADMIN_PAGES : CUSTOMER_PAGES;
  return {name: n, valid: !!pages[n], title: pages[n], q: new URLSearchParams(qs || '')};
}
window.addEventListener('hashchange', () => { if (me) render(); });
const PAGE_FN = () => ({dashboard: dashboardPage, customers: customersPage, readings: readingsPage, payments: paymentsPage,
  custbills: custBillsPage, settings: settingsPage, analysis: analysisPage, alerts: alertsPage,
  mybill: myBillPage, profile: profilePage, history: historyPage});
async function render() {
  const p = pageInfo(); if (!p.valid) return;
  document.querySelectorAll('#nav a').forEach(a => a.classList.toggle('active', a.dataset.page === p.name));
  $('#pageTitle').textContent = p.title;
  $('#page').innerHTML = '<div class="empty">Loading…</div>';
  try { await PAGE_FN()[p.name](p.q); } catch (e) { $('#page').innerHTML = `<div class="notice alert-danger">${esc(e.message)}</div>`; }
}
async function refreshAlertBadge() {
  try { const a = await api('/alerts'); const b = $('#alertBadge'); b.textContent = a.length; b.classList.toggle('hidden', !a.length); } catch {}
}

/* ---------------------------------------------------------------- shared bill components */
function breakdown(b) {
  return `<div class="breakdown">
    <div><span>Units used</span><b>${b.units}</b></div>
    <div><span>Free units</span><b>${b.freeUnits}</b></div>
    <div><span>Extra units charged</span><b>${b.extraUnits} × ${money(b.extraRate)}</b></div>
    <div class="line"><span>Electricity charges</span><b>${money(b.electricity)}</b></div>
    <div><span>Fine ${b.fine > 0 ? '(late payment)' : ''}</span><b>${money(b.fine)}</b></div>
    <div><span>GST (${Number(b.gstPercent)}%)</span><b>${money(b.gst)}</b></div>
    <div class="total"><span>${b.status === 'PAID' ? 'Total paid' : 'Total payable'}</span><b>${money(b.total)}</b></div></div>`;
}
function billCard(b) {
  let note;
  if (b.status === 'OVERDUE') note = `<div class="notice alert-danger">⚠ Overdue by ${b.daysOverdue} day(s). Last date was ${fdate(b.dueDate)}. Late fine of ${money(b.fine)} has been added.</div>`;
  else if (b.status === 'UNPAID') note = `<div class="notice">Pay on or before <b>${fdate(b.dueDate)}</b> to avoid a late fine of ${b.fineType === 'PERCENT' ? Number(b.fineValue) + '% of the bill' : money(b.fineValue)}.</div>`;
  else if (b.status === 'FREE') note = `<div class="notice success">🎉 Free bill: ${b.units} units is within your ${b.freeUnits} free units. Nothing to pay, just confirm it.</div>`;
  else note = `<div class="notice success">✔ Paid on ${esc(b.paidAt || '')} · Transaction ID ${esc(b.transactionId || '—')}</div>`;
  const action = b.status === 'PAID'
    ? `<button class="secondary" onclick="viewReceipt(${b.id})">View receipt</button>`
    : `<button class="primary" onclick="openPay(${b.id})">${b.free ? 'Confirm free bill (₹0)' : 'Pay now · ' + money(b.total)}</button>`;
  return `<div class="panel bill-card"><div class="bill-head"><div><h3>${period(b)} bill</h3><p class="muted">Bill date ${fdate(b.billDate)} · Due date <b>${fdate(b.dueDate)}</b></p></div>${pill(b)}</div>${note}${breakdown(b)}<div class="actions">${action}</div></div>`;
}
function billsTable(rows, admin, readonly = false) {
  if (!rows.length) return '<div class="empty">No bills found.</div>';
  return `<div class="table-wrap"><table><thead><tr>${admin ? '<th>Customer</th>' : ''}<th>Period</th><th>Units</th><th>Electricity</th><th>Fine</th><th>GST</th><th>Total</th><th>Due date</th><th>Status</th><th>Action</th></tr></thead><tbody>${rows.map(r => `<tr>
    ${admin ? `<td><a href="#custbills?id=${esc(r.customerId)}"><b>${esc(r.customerName)}</b></a><br><small>${esc(r.customerId)}</small></td>` : ''}
    <td>${period(r)}</td><td>${r.units}</td><td>${money(r.electricity)}</td><td>${money(r.fine)}</td><td>${money(r.gst)}</td><td><b>${money(r.total)}</b></td><td>${fdate(r.dueDate)}</td><td>${pill(r)}</td>
    <td>${admin || readonly ? `<button class="secondary small" onclick="viewReceipt(${r.id})">View</button>`
      : r.status === 'PAID' ? `<button class="secondary small" onclick="viewReceipt(${r.id})">Receipt</button>`
      : `<button class="primary small" onclick="openPay(${r.id})">${r.free ? 'Confirm' : 'Pay now'}</button>`}</td></tr>`).join('')}</tbody></table></div>`;
}
function receiptHtml(b) {
  return `<div class="receipt" id="receiptArea"><div class="r-head"><b>⚡ EBMS</b><span>Payment receipt</span></div>
    <div class="r-grid"><div><small>Customer</small><b>${esc(b.customerName)}</b></div><div><small>EB ID</small><b>${esc(b.customerId)}</b></div>
    <div><small>Billing month</small><b>${period(b)}</b></div><div><small>Units used</small><b>${b.units} (free ${b.freeUnits})</b></div>
    <div><small>Transaction ID</small><b>${esc(b.transactionId || '—')}</b></div><div><small>Paid on</small><b>${esc(b.paidAt || '—')}</b></div>
    <div><small>Payment method</small><b>${esc(b.method || '—')}</b></div><div><small>Due date</small><b>${fdate(b.dueDate)}</b></div></div>
    <div class="r-lines"><div><span>Electricity charges (${b.extraUnits} extra units × ${money(b.extraRate)})</span><b>${money(b.electricity)}</b></div>
    <div><span>Fine</span><b>${money(b.fine)}</b></div><div><span>GST (${Number(b.gstPercent)}%)</span><b>${money(b.gst)}</b></div>
    <div class="total"><span>Total paid</span><b>${money(b.total)}</b></div></div><div class="r-stamp">PAID</div></div>`;
}
function receiptModal(b) {
  openModal(`<h3>Payment receipt</h3><p class="muted">Demo payment – no real money was charged.</p>${receiptHtml(b)}
    <div class="actions" style="margin-top:16px"><button class="primary" onclick="window.print()">Print / save as PDF</button><button class="secondary" onclick="closeModal()">Close</button></div>`);
}
async function viewReceipt(id) {
  try {
    const b = await api('/bills/' + id);
    if (b.status === 'PAID') return receiptModal(b);
    openModal(`<h3>${period(b)} bill · ${esc(b.customerName)}</h3><p class="muted">${esc(b.customerId)} · Due ${fdate(b.dueDate)} · ${pill(b)}</p>${breakdown(b)}
      <div class="actions"><button class="secondary" onclick="closeModal()">Close</button></div>`);
  } catch (e) { toast(e.message); }
}

/* ---------------------------------------------------------------- Pay Now (customer, demo payment) */
async function openPay(id) {
  try {
    const b = await api('/bills/' + id);
    if (b.status === 'PAID') { toast('ALREADY PAID'); return render(); }
    openModal(`<h3>${b.free ? 'Confirm free bill' : 'Pay electricity bill'}</h3><p class="muted">${period(b)} · ${esc(b.customerId)}</p>${breakdown(b)}
      ${b.free ? '' : `<label>Payment method</label><div class="methods"><label><input type="radio" name="pm" value="UPI" checked> UPI</label><label><input type="radio" name="pm" value="CARD"> Card</label><label><input type="radio" name="pm" value="NETBANKING"> Net Banking</label></div><p class="muted small">Demo payment: no real money is charged.</p>`}
      <div class="actions"><button class="primary" id="payGo">${b.free ? 'Confirm' : 'Pay ' + money(b.total)}</button><button class="secondary" onclick="closeModal()">Cancel</button></div>`);
    $('#payGo').onclick = async () => {
      const m = (document.querySelector('input[name=pm]:checked') || {}).value || 'UPI';
      $('#payGo').disabled = true;
      try {
        const r = await api('/pay/' + id, {method: 'POST', body: {method: m}});
        window.__paid = r.bill;
        openModal(`<div class="center"><div class="success-tick">✔</div><h3>Payment successful</h3>
          <p class="muted">${esc(r.bill.customerName)} · ${period(r.bill)}</p><p><b style="font-size:24px">${money(r.bill.total)}</b></p>
          <p class="muted">Transaction ID<br><b style="color:#172033">${esc(r.transactionId)}</b></p>
          <div class="actions" style="justify-content:center"><button class="primary" onclick="receiptModal(window.__paid)">View receipt</button><button class="secondary" onclick="closeModal();render()">Done</button></div></div>`);
        render(); refreshAlertBadge();
      } catch (e) {
        toast(e.message);
        if (/ALREADY PAID/.test(e.message)) { closeModal(); render(); } else $('#payGo').disabled = false;
      }
    };
  } catch (e) { toast(e.message); }
}

/* ---------------------------------------------------------------- customer pages */
async function myBillPage() {
  const bills = await api('/bills');
  const pending = bills.filter(b => b.status !== 'PAID').sort((a, b) => (b.overdue - a.overdue) || (a.year - b.year) || (a.month - b.month));
  const latest = bills[0];
  const due = pending.reduce((s, b) => s + Number(b.total), 0);
  $('#page').innerHTML = shell('Welcome, ' + me.name, 'Your current bill, due date, fine, GST and total payable.')
    + `<div class="grid auto">${stat('Unique EB ID', `<span class="id-big" style="font-size:24px">${esc(me.customerId)}</span>`, 'Your customer ID')}
       ${stat('Current month units', latest ? latest.units : 0, latest ? period(latest) : 'No bill yet')}
       ${stat('Total payable now', money(due), pending.length + ' bill(s) pending')}
       ${stat('Bills paid', bills.filter(b => b.status === 'PAID').length, 'Receipts available')}</div>`
    + (pending.length ? `<h4 class="section">Bills to pay</h4>` + pending.map(billCard).join('')
      : latest ? `<div class="notice success" style="margin-top:18px">✔ No pending bills. Your latest bill is below.</div>` + billCard(latest)
      : '<div class="panel empty">No bill generated yet. Your bill appears here after Admin enters your monthly units.</div>')
    + `<div class="panel"><h3>Previous bill history</h3>${billsTable(bills.slice(0, 12), false)}${bills.length > 12 ? '<p class="muted"><a href="#history">View all bills →</a></p>' : ''}</div>`;
}
async function profilePage() {
  const c = await api('/me');
  $('#page').innerHTML = shell('My profile', 'Your account and tariff details.')
    + `<div class="panel"><div class="profile-grid"><div><small class="muted">Unique EB ID</small><span class="id-big">${esc(c.customerId)}</span></div>
      <div><small class="muted">Name</small><b>${esc(c.name)}</b></div><div><small class="muted">Phone</small><b>${esc(c.phone || '—')}</b></div>
      <div><small class="muted">Address</small><b>${esc(c.address || '—')}</b></div><div><small class="muted">Free units / month</small><b>${c.freeUnits} units</b></div>
      <div><small class="muted">Extra unit rate</small><b>${money(c.extraRate)} per unit</b></div><div><small class="muted">Monthly usage limit</small><b>${c.monthlyLimit} units</b></div>
      <div><small class="muted">GST</small><b>${Number(cfg.gstPercent)}%</b></div></div>
      <p class="muted" style="margin-top:18px">Only units above your free ${c.freeUnits} units are charged. Pay by the due date: after that a late fine of ${cfg.fineType === 'PERCENT' ? Number(cfg.fineValue) + '%' : money(cfg.fineValue)} is added, and GST applies to the bill plus fine.</p></div>
    <div class="panel"><h3>Change password</h3><form id="pwForm" class="form-grid"><div class="field"><label>Current password</label><input type="password" name="oldPassword" required></div>
      <div class="field"><label>New password (min 6 characters)</label><input type="password" name="newPassword" minlength="6" required></div><button class="primary">Change password</button></form></div>`;
  $('#pwForm').onsubmit = async e => {
    e.preventDefault();
    try { await api('/me/password', {method: 'POST', body: Object.fromEntries(new FormData(e.target))}); toast('Password changed'); e.target.reset(); } catch (x) { toast(x.message); }
  };
}
async function historyPage(q) {
  const y = q.get('year') || '';
  const rows = await api('/bills' + (y ? '?year=' + y : ''));
  $('#page').innerHTML = shell('Bill history', 'All your bills with payment status and receipts.')
    + `<div class="panel"><div class="actions"><label>Year</label><select id="hy"><option value="">All years</option>${years.map(v => `<option ${String(v) === y ? 'selected' : ''}>${v}</option>`).join('')}</select></div><div style="margin-top:18px">${billsTable(rows, false)}</div></div>`;
  $('#hy').onchange = e => location.hash = '#history' + (e.target.value ? '?year=' + e.target.value : '');
}

/* ---------------------------------------------------------------- analysis (both) */
async function analysisPage() {
  const admin = me.role === 'ADMIN';
  if (admin) customersCache = await api('/customers');
  const cy = new Date().getFullYear();
  $('#page').innerHTML = shell('Monthly analysis', admin ? 'Usage, billing and collection month by month.' : 'Your usage and bills month by month.')
    + `<div class="panel"><div class="actions"><label>Year</label><select id="anYear">${yearOptions(cy)}</select>
       ${admin ? `<label>Customer</label><select id="anCust"><option value="">All customers</option>${customersCache.map(c => `<option value="${esc(c.customerId)}">${esc(c.name)} · ${esc(c.customerId)}</option>`).join('')}</select>` : ''}</div><div id="anData"></div></div>`;
  const load = async () => {
    const c = admin ? $('#anCust').value : '';
    const d = await api('/analysis?year=' + $('#anYear').value + (c ? '&customerId=' + c : ''));
    const sum = k => d.reduce((s, x) => s + Number(x[k]), 0);
    const maxU = Math.max(1, ...d.map(x => x.units));
    $('#anData').innerHTML = `<div class="grid auto" style="margin-top:18px">${stat('Units used', sum('units'))}${stat('Electricity billed', money(sum('billed')))}${stat('Fine collected', money(sum('fine')))}${stat('GST collected', money(sum('gst')))}${stat('Total collected', money(sum('collected')))}</div>
      <div style="margin-top:22px">${d.map(x => `<div class="bar-row"><b>${monthName(x.month)}</b><div class="bar-track"><i style="width:${x.units / maxU * 100}%"></i></div><b>${x.units} units</b></div>`).join('')}</div>
      <div class="table-wrap" style="margin-top:14px"><table><thead><tr><th>Month</th><th>Bills</th><th>Paid</th><th>Unpaid</th><th>Units</th><th>Electricity</th><th>Fine</th><th>GST</th><th>Collected</th></tr></thead><tbody>${d.map(x => `<tr><td>${monthName(x.month)}</td><td>${x.bills}</td><td>${x.paid}</td><td>${x.unpaid}</td><td>${x.units}</td><td>${money(x.billed)}</td><td>${money(x.fine)}</td><td>${money(x.gst)}</td><td><b>${money(x.collected)}</b></td></tr>`).join('')}</tbody></table></div>`;
  };
  $('#anYear').onchange = load; if (admin) $('#anCust').onchange = load; await load();
}
async function alertsPage() {
  const a = await api('/alerts');
  $('#page').innerHTML = shell('Alerts', 'Usage-limit and overdue-bill notifications.') + (a.length ? a.map(x => `<div class="alert-row ${x.type === 'OVERDUE' ? 'danger' : ''}"><span class="ic">${x.type === 'OVERDUE' ? '⏰' : '⚠️'}</span>
    <div><b>${x.type === 'OVERDUE' ? 'Bill overdue' : 'Usage limit exceeded'}</b> · ${me.role === 'ADMIN' ? esc(x.customerName) + ' (' + esc(x.customerId) + ') · ' : ''}${monthName(x.month)} ${x.year}
    <p>${esc(x.message)}</p>${x.type === 'OVERDUE' && me.role === 'CUSTOMER' ? `<p><a href="#mybill">Pay now: ${money(x.total)} →</a></p>` : ''}</div></div>`).join('')
    : '<div class="panel empty">No alerts. Great job!</div>');
  const b = $('#alertBadge'); b.textContent = a.length; b.classList.toggle('hidden', !a.length);
}

/* ---------------------------------------------------------------- admin: dashboard */
async function dashboardPage(q) {
  const y = q.get('year') || '';
  const d = await api('/dashboard' + (y ? '?year=' + y : ''));
  const maxC = Math.max(1, ...d.chart.map(x => Number(x.collected)));
  $('#page').innerHTML = shell('Admin dashboard', 'Customers, bills, payments, fine and GST at a glance.')
    + `<div class="grid auto">${stat('Total customers', d.customers)}${stat('Total bills', d.totalBills)}${stat('Paid bills', d.paidBills, 'Payment completed')}
       ${stat('Unpaid bills', d.unpaidBills, d.overdueBills + ' overdue')}${stat('Free bills', d.freeBills, 'Within free units')}${stat('Overdue bills', d.overdueBills, 'Fine applies')}
       ${stat('Fine collection', money(d.fineCollection))}${stat('GST collection', money(d.gstCollection))}${stat('Revenue collected', money(d.revenue))}${stat('Pending amount', money(d.pendingAmount), 'Incl. fine + GST')}</div>
    <div class="panel"><div class="actions" style="justify-content:space-between"><h3 style="margin:0">Collection by month</h3><select id="dy">${yearOptions(d.year)}</select></div>
      <div style="margin-top:16px">${d.chart.map(x => `<div class="bar-row"><b>${monthName(x.month)}</b><div class="bar-track blue"><i style="width:${Number(x.collected) / maxC * 100}%"></i></div><b>${money(x.collected)}</b></div>`).join('')}</div></div>
    <div class="panel"><h3>Overdue bills</h3>${d.overdueList.length ? billsTable(d.overdueList, true) : '<div class="empty">No overdue bills.</div>'}</div>
    <div class="panel"><h3>Recent bills</h3>${billsTable(d.recentBills, true)}</div>`;
  $('#dy').onchange = e => location.hash = '#dashboard?year=' + e.target.value;
}

/* ---------------------------------------------------------------- admin: customers */
async function customersPage() {
  customersCache = await api('/customers');
  $('#page').innerHTML = shell('Customer management', 'Create customers with a unique EB ID and set free units and extra unit rate for each.')
    + `<div class="panel"><h3>Add customer</h3><form id="cf" class="form-grid">
      <div class="field"><label>Customer name</label><input name="name" required></div><div class="field"><label>Phone (10 digits)</label><input name="phone" pattern="\\d{10}" maxlength="10"></div>
      <div class="field wide"><label>Address</label><input name="address"></div>
      <div class="field"><label>Password for customer login</label><input name="password" minlength="6" required></div>
      <div class="field"><label>Monthly usage limit (alert above this)</label><input name="monthlyLimit" type="number" min="1" value="300" required></div>
      <div class="field"><label>Free units per month</label><input name="freeUnits" type="number" min="0" value="${cfg.freeUnits}" required></div>
      <div class="field"><label>Extra unit rate (₹ per unit)</label><input name="extraRate" type="number" min="0" step="0.01" value="${Number(cfg.extraRate).toFixed(2)}" required></div>
      <button class="primary">Create customer</button></form><div id="newC"></div></div>
    <div class="panel"><h3>Registered customers</h3>${customersCache.length ? `<div class="table-wrap"><table><thead><tr><th>EB ID</th><th>Name</th><th>Phone</th><th>Free units</th><th>Extra rate</th><th>Limit</th><th>Bills</th><th>Actions</th></tr></thead><tbody>
      ${customersCache.map(c => `<tr><td><b>${esc(c.customerId)}</b></td><td>${esc(c.name)}</td><td>${esc(c.phone || '—')}</td><td>${c.freeUnits}</td><td>${money(c.extraRate)}</td><td>${c.monthlyLimit}</td><td>${c.billCount}${c.unpaidCount ? ` <span class="pill unpaid">${c.unpaidCount} unpaid</span>` : ''}</td>
      <td class="actions"><button class="secondary small" onclick="location.hash='#custbills?id=${esc(c.customerId)}'">Bills</button><button class="secondary small" onclick="editCustomer('${esc(c.customerId)}')">Edit</button><button class="secondary small" onclick="resetPw('${esc(c.customerId)}')">Password</button><button class="secondary small" onclick="delCustomer('${esc(c.customerId)}')">Delete</button></td></tr>`).join('')}</tbody></table></div>` : '<div class="empty">No customers yet.</div>'}</div>`;
  $('#cf').onsubmit = async e => {
    e.preventDefault();
    try {
      const r = await api('/customers', {method: 'POST', body: Object.fromEntries(new FormData(e.target))});
      toast('Customer created: ' + r.customerId); await customersPage();
      $('#newC').innerHTML = `<div class="notice success">Customer created. Unique ID: <b>${esc(r.customerId)}</b>. Share this ID and the password with the customer.</div>`;
    } catch (x) { toast(x.message); }
  };
}
function editCustomer(id) {
  const c = customersCache.find(x => x.customerId === id); if (!c) return;
  openModal(`<h3>Edit ${esc(c.name)} · ${esc(c.customerId)}</h3><form id="ef" class="form-grid">
    <div class="field"><label>Name</label><input name="name" value="${esc(c.name)}" required></div><div class="field"><label>Phone</label><input name="phone" value="${esc(c.phone)}" pattern="\\d{10}" maxlength="10"></div>
    <div class="field wide"><label>Address</label><input name="address" value="${esc(c.address)}"></div>
    <div class="field"><label>Monthly usage limit</label><input name="monthlyLimit" type="number" min="1" value="${c.monthlyLimit}" required></div>
    <div class="field"><label>Free units</label><input name="freeUnits" type="number" min="0" value="${c.freeUnits}" required></div>
    <div class="field"><label>Extra unit rate (₹)</label><input name="extraRate" type="number" min="0" step="0.01" value="${Number(c.extraRate).toFixed(2)}" required></div></form>
    <p class="muted small">Changes apply to bills generated after saving.</p>
    <div class="actions"><button class="primary" id="es">Save changes</button><button class="secondary" onclick="closeModal()">Cancel</button></div>`);
  $('#es').onclick = async () => {
    const f = $('#ef'); if (!f.reportValidity()) return;
    try { await api('/customers/' + id, {method: 'PUT', body: Object.fromEntries(new FormData(f))}); closeModal(); toast('Customer updated'); customersPage(); } catch (x) { toast(x.message); }
  };
}
function resetPw(id) {
  openModal(`<h3>Set new password for ${esc(id)}</h3><div class="field" style="margin:14px 0"><label>New password (min 6 characters)</label><input id="npw" minlength="6"></div>
    <div class="actions"><button class="primary" id="ps">Save password</button><button class="secondary" onclick="closeModal()">Cancel</button></div>`);
  $('#ps').onclick = async () => { try { await api('/customers/' + id + '/password', {method: 'POST', body: {password: $('#npw').value}}); closeModal(); toast('Password updated'); } catch (x) { toast(x.message); } };
}
async function delCustomer(id) {
  if (!confirm('Delete customer ' + id + ' with all bills and payments? This cannot be undone.')) return;
  try { await api('/customers/' + id, {method: 'DELETE'}); toast('Customer deleted'); customersPage(); } catch (x) { toast(x.message); }
}

/* ---------------------------------------------------------------- admin: new reading -> generate bill */
function addDays(iso, n) { const [y, m, d] = iso.split('-').map(Number); return new Date(Date.UTC(y, m - 1, d + n)).toISOString().slice(0, 10); }
async function readingsPage() {
  customersCache = await api('/customers');
  const now = new Date();
  $('#page').innerHTML = shell('New reading & generate bill', 'Enter this month\'s units. Only units above the free units are charged.')
    + `<div class="panel"><form id="rf" class="form-grid">
      <div class="field wide"><label>Customer name & EB ID</label><select name="customerId" id="rc" required><option value="">Select customer…</option>${customersCache.map(c => `<option value="${esc(c.customerId)}">${esc(c.name)} · ${esc(c.customerId)}</option>`).join('')}</select></div>
      <div class="field"><label>Billing month</label><select name="month" id="rm">${MONTHS.map((m, i) => `<option value="${i + 1}" ${i === now.getMonth() ? 'selected' : ''}>${m}</option>`).join('')}</select></div>
      <div class="field"><label>Year</label><select name="year" id="ry">${yearOptions(now.getFullYear())}</select></div>
      <div class="field"><label>Current month units</label><input name="units" id="ru" type="number" min="0" required placeholder="e.g. 250"></div>
      <div class="field"><label>Bill date (optional)</label><input name="billDate" id="rd" type="date"></div>
      <button class="primary">Generate bill</button></form><div id="hint" class="hint-box">Select a customer and enter the units to see the calculation.</div><div id="rr"></div></div>`;
  const hint = () => {
    const c = customersCache.find(x => x.customerId === $('#rc').value), u = $('#ru').value;
    if (!c) { $('#hint').textContent = 'Select a customer and enter the units to see the calculation.'; return; }
    const bd = $('#rd').value || `${$('#ry').value}-${String($('#rm').value).padStart(2, '0')}-${String(cfg.billingDay).padStart(2, '0')}`;
    let t = `<b>${esc(c.name)}</b> · Free units ${c.freeUnits} · Extra rate ${money(c.extraRate)} · Usage limit ${c.monthlyLimit}<br>Bill date ${fdate(bd)} → last date to pay <b>${fdate(addDays(bd, cfg.dueDays))}</b> (late fine from the next day)`;
    if (u !== '') { const x = Math.max(0, u - c.freeUnits); t += `<br>${x === 0 ? '<b>FREE bill</b>: within free units (₹0.00)' : `Extra units: <b>${x}</b> × ${money(c.extraRate)} = <b>${money(x * c.extraRate)}</b> + GST ${Number(cfg.gstPercent)}%`}${Number(u) > c.monthlyLimit ? '<br><b style="color:#b31327">⚠ Above the customer\'s usage limit: an alert will show.</b>' : ''}`; }
    $('#hint').innerHTML = t;
  };
  ['rc', 'rm', 'ry', 'ru', 'rd'].forEach(i => $('#' + i).addEventListener('input', hint));
  $('#rf').onsubmit = async e => {
    e.preventDefault();
    const b = Object.fromEntries(new FormData(e.target));
    try {
      const r = await api('/readings', {method: 'POST', body: b});
      const bill = r.bill;
      $('#rr').innerHTML = `<div class="notice ${r.overLimit ? 'alert-danger' : 'success'}">${esc(r.message)}${r.replaced ? ' (existing unpaid bill for this month was updated)' : ''}</div>
        <h4 class="section">${esc(bill.customerName)} · ${esc(bill.customerId)} · ${period(bill)} ${pill(bill)}</h4><p class="muted">Bill date ${fdate(bill.billDate)} · Last date to pay ${fdate(bill.dueDate)}. The customer pays from their own login.</p>${breakdown(bill)}`;
      toast(r.overLimit ? '⚠ Usage limit crossed! Alert created.' : 'Bill generated'); refreshAlertBadge();
    } catch (x) { toast(x.message); }
  };
}

/* ---------------------------------------------------------------- admin: payment tracking */
async function paymentsPage(q) {
  const y = q.get('year') || '', st = q.get('status') || '', s = q.get('q') || '';
  const params = new URLSearchParams(); if (y) params.set('year', y); if (s) params.set('q', s);
  const all = await api('/bills' + (params.toString() ? '?' + params : ''));
  const count = k => all.filter(b => b.status === k).length;
  const rows = all.filter(b => !st || (st === 'PENDING' ? b.status === 'UNPAID' || b.status === 'OVERDUE' : st === 'FREE' ? b.free : b.status === st));
  $('#page').innerHTML = shell('Payment tracking', 'See who has paid and who has not. Admin tracks only; payment is done by the customer.')
    + `<div class="grid auto">${stat('Paid', count('PAID'), 'Payment completed')}${stat('Unpaid', count('UNPAID') + count('OVERDUE'), 'Waiting for payment')}${stat('Overdue', count('OVERDUE'), 'Fine applies')}${stat('Free bills', all.filter(b => b.free).length, 'Within free units')}${stat('Total bills', all.length)}</div>
    <div class="panel"><div class="actions"><label>Year</label><select id="py"><option value="">All years</option>${years.map(v => `<option ${String(v) === y ? 'selected' : ''}>${v}</option>`).join('')}</select>
      <label>Status</label><select id="ps">${[['', 'All'], ['PAID', 'Paid'], ['PENDING', 'Unpaid (incl. overdue)'], ['UNPAID', 'Unpaid, not overdue'], ['OVERDUE', 'Overdue'], ['FREE', 'Free']].map(([v, t]) => `<option value="${v}" ${v === st ? 'selected' : ''}>${t}</option>`).join('')}</select>
      <input id="pq" placeholder="Search name or EB ID" value="${esc(s)}" style="max-width:240px"></div>
      <div style="margin-top:18px">${rows.length ? `<div class="table-wrap"><table><thead><tr><th>Customer</th><th>Period</th><th>Units</th><th>Electricity</th><th>Fine</th><th>GST</th><th>Total</th><th>Due date</th><th>Status</th><th>Paid on</th><th>Transaction</th><th></th></tr></thead><tbody>${rows.map(r => `<tr>
      <td><a href="#custbills?id=${esc(r.customerId)}"><b>${esc(r.customerName)}</b></a><br><small>${esc(r.customerId)}</small></td><td>${period(r)}</td><td>${r.units}</td><td>${money(r.electricity)}</td><td>${money(r.fine)}</td><td>${money(r.gst)}</td><td><b>${money(r.total)}</b></td><td>${fdate(r.dueDate)}</td><td>${pill(r)}</td>
      <td>${esc(r.paidAt || '—')}</td><td>${esc(r.transactionId || '—')}${r.method ? `<br><small>${esc(r.method)}</small>` : ''}</td><td><button class="secondary small" onclick="viewReceipt(${r.id})">View</button></td></tr>`).join('')}</tbody></table></div>` : '<div class="empty">No bills match.</div>'}</div></div>`;
  const go = () => location.hash = '#payments?' + new URLSearchParams({year: $('#py').value, status: $('#ps').value, q: $('#pq').value.trim()}).toString();
  $('#py').onchange = go; $('#ps').onchange = go; $('#pq').onkeydown = e => { if (e.key === 'Enter') go(); };
}

/* ---------------------------------------------------------------- admin: individual customer bill details */
async function custBillsPage(q) {
  customersCache = await api('/customers');
  const id = q.get('id') || '';
  let body = '<div class="panel empty">Select a customer to see profile, payment history and every bill.</div>';
  if (id) {
    const [c, bills] = await Promise.all([api('/customers/' + id), api('/bills?customerId=' + id)]);
    const paid = bills.filter(b => b.status === 'PAID'), pend = bills.filter(b => b.status === 'UNPAID' || b.status === 'OVERDUE');
    body = `<div class="panel"><div class="profile-grid"><div><small class="muted">EB ID</small><span class="id-big">${esc(c.customerId)}</span></div><div><small class="muted">Name</small><b>${esc(c.name)}</b></div>
      <div><small class="muted">Phone</small><b>${esc(c.phone || '—')}</b></div><div><small class="muted">Free units</small><b>${c.freeUnits}</b></div><div><small class="muted">Extra rate</small><b>${money(c.extraRate)}</b></div><div><small class="muted">Usage limit</small><b>${c.monthlyLimit}</b></div></div></div>
      <div class="grid auto" style="margin-top:16px">${stat('Total bills', bills.length)}${stat('Paid', paid.length)}${stat('Unpaid', pend.length)}${stat('Total paid', money(paid.reduce((s, b) => s + Number(b.total), 0)))}${stat('Amount due', money(pend.reduce((s, b) => s + Number(b.total), 0)))}</div>
      <div class="panel"><h3>All bills & payment history</h3>${billsTable(bills, false, true)}</div>`;
  }
  $('#page').innerHTML = shell('Customer bill details', 'Individual customer bills and payment status.')
    + `<div class="panel"><div class="actions"><label>Customer</label><select id="cs"><option value="">Select customer…</option>${customersCache.map(c => `<option value="${esc(c.customerId)}" ${c.customerId === id ? 'selected' : ''}>${esc(c.name)} · ${esc(c.customerId)}</option>`).join('')}</select></div></div>` + body;
  $('#cs').onchange = e => location.hash = '#custbills' + (e.target.value ? '?id=' + e.target.value : '');
}

/* ---------------------------------------------------------------- admin: settings */
async function settingsPage() {
  cfg = await api('/settings');
  $('#page').innerHTML = shell('Admin settings', 'Defaults for new customers and for every bill generated after saving.')
    + `<div class="panel"><form id="sf" class="form-grid">
      <div class="field"><label>Free unit limit (per month)</label><input name="freeUnits" type="number" min="0" value="${cfg.freeUnits}" required></div>
      <div class="field"><label>Extra unit rate (₹ per unit)</label><input name="extraRate" type="number" min="0" step="0.01" value="${Number(cfg.extraRate).toFixed(2)}" required></div>
      <div class="field"><label>GST percentage (%)</label><input name="gstPercent" type="number" min="0" max="100" step="0.01" value="${Number(cfg.gstPercent)}" required></div>
      <div class="field"><label>Billing day of month (bill date)</label><input name="billingDay" type="number" min="1" max="28" value="${cfg.billingDay}" required></div>
      <div class="field"><label>Bill due date: days after bill date</label><input name="dueDays" type="number" min="0" max="90" value="${cfg.dueDays}" required></div>
      <div class="field"><label>Late fine type</label><select name="fineType"><option value="FIXED" ${cfg.fineType === 'FIXED' ? 'selected' : ''}>Fixed amount (₹)</option><option value="PERCENT" ${cfg.fineType === 'PERCENT' ? 'selected' : ''}>Percentage of bill (%)</option></select></div>
      <div class="field"><label>Late payment fine (₹ or %)</label><input name="fineValue" type="number" min="0" step="0.01" value="${Number(cfg.fineValue)}" required></div>
      <button class="primary">Save settings</button></form></div>
    <div class="panel"><h3>How it works</h3><p class="muted">Bill date = billing day of the billing month. Last date = bill date + due days (1 Dec + 14 days = 15 Dec). From the day after the last date, the late fine is added.
      GST is calculated on (electricity charges + fine). Example: electricity ₹250 + fine ₹50 = ₹300, GST 18% = ₹54, total payable ₹354.
      Each customer's free units and extra unit rate can also be changed in Customer management. New values apply to bills generated afterwards.</p></div>
    <div class="panel"><h3>Change admin password</h3><form id="apw" class="form-grid"><div class="field"><label>Current password</label><input type="password" name="oldPassword" autocomplete="current-password" required></div>
      <div class="field"><label>New password (min 6 characters)</label><input type="password" name="newPassword" minlength="6" autocomplete="new-password" required></div><button class="primary">Change password</button></form></div>`;
  $('#sf').onsubmit = async e => {
    e.preventDefault();
    try { cfg = await api('/settings', {method: 'PUT', body: Object.fromEntries(new FormData(e.target))}); toast('Settings saved'); } catch (x) { toast(x.message); }
  };
  $('#apw').onsubmit = async e => {
    e.preventDefault();
    try { await api('/me/password', {method: 'POST', body: Object.fromEntries(new FormData(e.target))}); toast('Admin password changed'); e.target.reset(); } catch (x) { toast(x.message); }
  };
}
