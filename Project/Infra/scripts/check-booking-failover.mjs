#!/usr/bin/env node
// Evidence for #281 (PP-BOOK-U01): quotes, paid orders and approvals while one of two Booking copies crashes, stops and
// comes back, and how long each takes.
//
// It kills and stops Booking copies and makes four bookings, so use a DISPOSABLE LOCAL STACK only. It plays the
// Customer Portal: nothing else may answer rs.cp.customer.request meanwhile. From Project/Infra, with a test room:
//
//   docker compose up -d
//   mkdir -p /tmp/pp-check && cp scripts/check-booking-failover.mjs /tmp/pp-check
//   npm install --no-save --prefix /tmp/pp-check kafkajs
//   node /tmp/pp-check/check-booking-failover.mjs --stop-booking-service --room <roomId> --check-in 2027-03-01
//
// The room needs one free unit for the eight nights from --check-in. PP_ACCESS_TOKEN is the token of the provider who owns
// it; the dev Gateway needs none. It reads GATEWAY_PORT, DISCOVERY_PORT and the Eureka login from .env (or the
// environment). Exit code 0 means that every check passed. A copy that it stopped is started again when it ends, also
// after a failure or Ctrl+C. After kill -9, run: docker compose up -d booking-service
import { execFile, spawnSync } from 'node:child_process';
import { randomUUID } from 'node:crypto';
import { existsSync } from 'node:fs';
import { parseArgs, promisify } from 'node:util';
import kafkajs from 'kafkajs';

if (existsSync('.env')) process.loadEnvFile('.env'); // the environment wins
const { GATEWAY_PORT, DISCOVERY_PORT, EUREKA_USERNAME, EUREKA_PASSWORD, PP_ACCESS_TOKEN } = process.env;
const GATEWAY = `http://localhost:${GATEWAY_PORT || 8080}`;
const EUREKA = `http://localhost:${DISCOVERY_PORT || 8761}/eureka/apps/BOOKING-SERVICE`;
const SERVICE = 'booking-service';
const GROUP = 'rs.pp.booking';
const REQUESTS = 'rs.pp.booking.request';
const LISTEN = ['rs.cp.customer.request', 'rs.pp.booking.response'];
const CP_ATTEMPTS = 4; // CP sends a request four times, five seconds apart, and then gives up (D1)
const CP_WAIT = 5_000;
const RECOVERY = 120_000; // how long a started copy may take to join

const { values: options } = parseArgs({
  options: {
    'stop-booking-service': { type: 'boolean' },
    room: { type: 'string' },
    'check-in': { type: 'string' },
  },
});

let failures = 0;
const stoppedCopies = new Set();

function giveUp(reason) {
  console.error(`STOP  ${reason}`);
  process.exit(2);
}

function check(what, passed, detail) {
  if (!passed) failures++;
  console.log(`${passed ? 'PASS' : 'FAIL'}  ${what} (${detail})`);
}

function docker(...args) {
  const done = spawnSync('docker', args, { encoding: 'utf8' });
  if (done.status !== 0) giveUp(`docker ${args.slice(0, 3).join(' ')} failed: ${done.stderr?.trim()}`);
  return done.stdout.trim();
}

// Every way out ends here, except kill -9. Docker does nothing for a start while the copy is still stopping, so the stop
// is waited for first. Both run in their own session, so a Ctrl+C in the terminal does not reach them, and Node takes a
// second signal only when they are done.
process.on('exit', () => {
  if (!stoppedCopies.size) return;
  console.error('Starting the stopped copy again. This can take 40 s.');
  for (const command of ['stop', 'start']) spawnSync('docker', [command, ...stoppedCopies], { detached: true });
});
process.stdout.on('error', () => {}); // a closed terminal must not end the script in the middle of the lines above
process.stderr.on('error', () => {});
for (const signal of ['SIGINT', 'SIGTERM', 'SIGHUP']) process.on(signal, () => process.exit(2));

if (!options['stop-booking-service']) {
  giveUp('this stops a copy of Booking Service. Add --stop-booking-service when that is fine.');
}
if (!existsSync('docker-compose.yml')) giveUp('run it from Project/Infra.');
if (!options.room || !/^\d{4}-\d\d-\d\d$/.test(options['check-in'] ?? '')) giveUp('--room and --check-in are needed.');

const sleep = (ms) => new Promise((done) => setTimeout(done, ms));
const seconds = (ms) => `${(ms / 1000).toFixed(1)} s`;

/** Asks every 200 ms until the condition holds. Returns the time since the start, or null at the limit. */
async function timeUntil(condition, started) {
  while (Date.now() - started < RECOVERY) {
    if (await condition()) return Date.now() - started;
    await sleep(200);
  }
  return null;
}

// ---- The Customer Portal

const kafka = new kafkajs.Kafka({ clientId: 'booking-failover-check', brokers: ['localhost:29092'], logLevel: kafkajs.logLevel.NOTHING });
const admin = kafka.admin();
const producer = kafka.producer();
const consumer = kafka.consumer({ groupId: `booking-failover-check-${randomUUID()}` });
const waiting = new Map();

const send = (topic, key, partition, type, correlationId, payload, attempt = 1) => producer.send({
  topic,
  messages: [{ key, partition, value: JSON.stringify(
    { messageId: randomUUID(), correlationId, type, timestamp: new Date().toISOString(), attempt, payload }) }],
});

async function onMessage({ topic, message }) {
  const { correlationId, attempt, payload } = JSON.parse(message.value.toString());
  if (topic === 'rs.cp.customer.request') {
    const data = { customerId: payload.customerId, membership: 'STANDARD', premiumUntil: null };
    await send('rs.cp.customer.response', message.key?.toString(), undefined, 'membership.get.response', correlationId, { data }, attempt);
  } else {
    waiting.get(correlationId)?.(payload);
  }
}

/** Sends a request like CP does, to the given partition. Returns the data and the time until the answer. */
async function ask(partition, key, type, correlationId, payload) {
  const started = Date.now();
  let answer;
  waiting.set(correlationId, (value) => { if (!value.error?.retryable) answer ??= value; }); // CP asks again after such an error
  for (let attempt = 1; attempt <= CP_ATTEMPTS && !answer; attempt++) {
    await send(REQUESTS, key, partition, type, correlationId, payload, attempt);
    while (!answer && Date.now() - started < attempt * CP_WAIT) await sleep(20);
  }
  const took = Date.now() - started;
  if (!answer) throw new Error(`no answer to ${type} in ${seconds(took)}`);
  if (!answer.data || answer.data.error) throw new Error(`${type} was refused: ${JSON.stringify(answer)}`);
  return { data: answer.data, took };
}

/** PP-08 for one unit and two nights. Each of the four bookings has nights of its own. */
async function quote(partition, number) {
  const id = randomUUID().slice(0, 8);
  const day = (offset) => new Date(Date.parse(options['check-in']) + offset * 86_400_000).toISOString().slice(0, 10);
  const stay = {
    customerId: `c-${id}`, platformId: 'platform-14', roomId: options.room, checkIn: day(number * 2),
    checkOut: day(number * 2 + 2), quantity: 1, adults: 1, children: 0,
  };
  const asked = await ask(partition, `qr-${id}`, 'booking.quote.request', `quote-${id}`, { quoteRequestId: `qr-${id}`, ...stay });
  return { id, stay, took: asked.took, ...asked.data };
}

/** PP-04. */
function pay(partition, { id, stay, quoteId, providerId, branchId, membership, totalAmount }) {
  return ask(partition, `o-${id}`, 'booking.create.request', `order-${id}`, {
    orderId: `o-${id}`, quoteId, quoteRequestId: `qr-${id}`, ...stay, customerName: 'Failover Check',
    customerEmail: 'customer@example.com', providerId, branchId, membership, totalAmount, paymentProvider: 'PAYPAL',
    cpPaymentId: `pay-${id}`, paymentStatus: 'SUCCEEDED', captureReference: `capture-${id}`, merchantReference: `o-${id}`,
    baseAmount: totalAmount, gatewayAmount: totalAmount, fxQuoteId: null, fxRate: null, paidAt: new Date().toISOString(),
    idempotencyKey: `booking-${id}-v1`,
  });
}

// ---- The Provider Portal

async function viaGateway(method, path) {
  const started = Date.now();
  const headers = PP_ACCESS_TOKEN ? { Authorization: `Bearer ${PP_ACCESS_TOKEN}` } : {};
  const response = await fetch(GATEWAY + path, { method, headers, signal: AbortSignal.timeout(40_000) });
  await response.arrayBuffer();
  return { status: response.status, took: Date.now() - started };
}

/** The addresses of the copies that Eureka lists as UP, and when each registered. It lists a crashed copy for a while. */
async function registered() {
  const login = Buffer.from(`${EUREKA_USERNAME}:${EUREKA_PASSWORD}`).toString('base64');
  const response = await fetch(EUREKA, { headers: { Accept: 'application/json', Authorization: `Basic ${login}` } });
  if (response.status === 404) return [];
  if (!response.ok) giveUp(`Eureka answered ${response.status}`);
  return (await response.json()).application.instance.filter((copy) => copy.status === 'UP')
    .map((copy) => ({ address: copy.ipAddr, since: Number(copy.lastUpdatedTimestamp) }));
}

/** Which copy reads which partitions of the request topic, by address. */
async function partitions() {
  const { groups: [group] } = await admin.describeGroups([GROUP]);
  const owners = new Map();
  for (const member of group.members) {
    if (!member.memberAssignment.length) continue; // Kafka is still sharing them out
    const own = kafkajs.AssignerProtocol.MemberAssignment.decode(member.memberAssignment)?.assignment[REQUESTS] ?? [];
    if (own.length) owners.set(member.clientHost.replace('/', ''), own);
  }
  return owners;
}

const addressOf = (copy) => docker('inspect', '-f', '{{range .NetworkSettings.Networks}}{{.IPAddress}}{{end}}', copy);

/** Both copies are in Eureka and each has requests to read. A copy that was started again has to register again. */
async function awaitBothCopies(copies, restarted) {
  const started = Date.now();
  if (restarted) {
    docker('start', restarted);
    stoppedCopies.delete(restarted);
  }
  const addresses = copies.map(addressOf);
  const returned = restarted && addressOf(restarted);
  const inEureka = timeUntil(async () => {
    const up = await registered();
    return addresses.every((address) => up.some((copy) => copy.address === address
      && (address !== returned || copy.since >= started)));
  }, started);
  const inKafka = timeUntil(async () => {
    const owners = await partitions();
    return addresses.every((address) => owners.has(address));
  }, started);
  const [eureka, shared] = await Promise.all([inEureka, inKafka]);
  const time = (took) => (took === null ? `not within ${seconds(RECOVERY)}`
    : restarted ? `${seconds(took)} after the start` : 'both');
  check('both copies are registered in Eureka', eureka !== null, time(eureka));
  check('both copies read requests from Kafka', shared !== null, time(shared));
  if (eureka === null || shared === null) giveUp('the next checks need both copies.');
}

/** Loads the bookings page and approves. Some of these requests meet the missing copy first. */
async function checkGateway(bookingId) {
  const pages = [];
  for (let i = 0; i < 6; i++) pages.push(await viaGateway('GET', '/api/v1/bookings'));
  check('the bookings page loads 6 times', pages.every((page) => page.status === 200),
    `${pages.map((page) => page.status).join(' ')}, slowest ${seconds(Math.max(...pages.map((page) => page.took)))}`);
  const approval = await viaGateway('POST', `/api/v1/bookings/${bookingId}/approve`);
  check('an approval works', approval.status === 200, `${approval.status} in ${seconds(approval.took)}`);
}

/** PP-08 and PP-04 on one partition. The booking is approved later, while a copy is missing. */
async function book(partition, number) {
  const held = await quote(partition, number);
  check('a quote holds the room', held.inventoryHoldStatus === 'HELD', seconds(held.took));
  const order = await pay(partition, held);
  check('a paid order is accepted', order.data.orderDecision === 'ACCEPTED', seconds(order.took));
  return order.data.bookingId;
}

/** Books on a partition that the given copy read, and uses the Gateway meanwhile. Returns the new booking. */
async function use(partition, number, toApprove) {
  const [booking] = await Promise.all([book(partition, number), checkGateway(toApprove)]);
  return booking;
}

const partitionOf = async (copy) => (await partitions()).get(addressOf(copy))[0];

async function main() {
  const copies = docker('compose', 'ps', '-q', '--status', 'running', SERVICE).split('\n').filter(Boolean);
  if (copies.length !== 2) giveUp(`${copies.length} running copies of ${SERVICE}, but this needs 2: docker compose up -d`);
  await Promise.all([admin.connect(), producer.connect(), consumer.connect()]);
  const existing = await admin.listTopics();
  const missing = ['rs.cp.customer.response', REQUESTS, ...LISTEN].filter((topic) => !existing.includes(topic));
  if (missing.length) await admin.createTopics({ topics: missing.map((topic) => ({ topic, numPartitions: 3 })) });
  await consumer.subscribe({ topics: LISTEN });
  const joined = new Promise((done) => consumer.on(consumer.events.GROUP_JOIN, done));
  await consumer.run({ eachMessage: onMessage });
  await joined;
  await sleep(1_500); // the first fetch sets where reading starts

  console.log('== Both copies run ==');
  await awaitBothCopies(copies);
  const first = await book(0, 0);
  if (failures) giveUp('nothing was stopped, because the checks before the outage failed.');

  console.log('== One copy crashes ==');
  const ofFirstCopy = await partitionOf(copies[0]);
  stoppedCopies.add(copies[0]);
  docker('kill', copies[0]);
  const second = await use(ofFirstCopy, 1, first);
  await awaitBothCopies(copies, copies[0]);

  console.log('== The other copy is stopping ==');
  const ofSecondCopy = await partitionOf(copies[1]);
  stoppedCopies.add(copies[1]);
  const stopping = promisify(execFile)('docker', ['stop', copies[1]]);
  const third = await use(ofSecondCopy, 2, second);
  await stopping;
  console.log('== It has stopped ==');
  await use(ofSecondCopy, 3, third);
  await awaitBothCopies(copies, copies[1]);

  console.log(failures ? `\n${failures} check(s) failed` : '\nAll checks passed');
  process.exit(failures ? 1 : 0);
}

main().catch((error) => giveUp(error.message));
