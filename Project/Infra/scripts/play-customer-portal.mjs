// Plays the Customer Portal on a local Kafka for the web app check (web-app-check.md, M2-69).
// Local test stacks only: it answers for every customer and says that every payment succeeded.
//
//   node play-customer-portal.mjs                                       answer membership and rating questions until Ctrl+C
//   node play-customer-portal.mjs --reviews 0                           the same, for a provider without reviews
//   node play-customer-portal.mjs --room <roomId> --check-in 2027-02-01 --check-out 2027-02-03 --name "Ana"
//                                                                       also send one paid booking
//
// Needs kafkajs (npm install --no-save kafkajs). KAFKA is the broker, default localhost:29092.
import { randomUUID } from 'node:crypto';
import { parseArgs } from 'node:util';
import { Kafka, logLevel } from 'kafkajs';

const { values: options } = parseArgs({
  options: {
    room: { type: 'string' },
    'check-in': { type: 'string' },
    'check-out': { type: 'string' },
    name: { type: 'string', default: 'Test Guest' },
    reviews: { type: 'string', default: '13' },
  },
});
if (options.room && !(options['check-in'] && options['check-out'])) {
  console.error('--room needs --check-in and --check-out');
  process.exit(2);
}

const broker = process.env.KAFKA ?? 'localhost:29092';
if (!/^(localhost|127\.\d+\.\d+\.\d+):\d+$/.test(broker)) {
  console.error('Only a Kafka on this computer is allowed: this script makes up payments.');
  process.exit(2);
}

const LISTEN = [
  'rs.cp.customer.request', // CP-04 membership
  'rs.cp.rating.request', // CP-02 numbers, CP-03 reviews
  'rs.pp.booking.response', // PP-08 quote and PP-04 order answers
  'rs.pp.booking.outcome', // CP-01 confirmed, declined or cancelled
  'rs.cp.payment.command.request', // PP-09 money return
];
const SEND = ['rs.cp.customer.response', 'rs.cp.rating.response', 'rs.pp.booking.request'];

const reviews = Array.from({ length: Number(options.reviews) }, (_, i) => ({
  reviewId: `r${i}`,
  customerName: `Guest ${i + 1}`,
  overall: 5 - (i % 3),
  comment: i % 4 ? `Comment number ${i + 1}, a quiet room.` : null,
  createdAt: new Date(Date.now() - i * 86_400_000).toISOString(),
}));
const average = reviews.length ? reviews.reduce((sum, r) => sum + r.overall, 0) / reviews.length : null;

const kafka = new Kafka({ clientId: 'played-customer-portal', brokers: [broker], logLevel: logLevel.ERROR });
const producer = kafka.producer();
const consumer = kafka.consumer({ groupId: `played-customer-portal-${randomUUID()}` });
const waiting = new Map();

function send(topic, key, type, correlationId, payload, attempt = 1) {
  const message = { messageId: randomUUID(), correlationId, type, timestamp: new Date().toISOString(), attempt, payload };
  return producer.send({ topic, messages: [{ key, value: JSON.stringify(message) }] });
}

function ratingAnswer({ type, payload }) {
  if (type === 'rating.stats.request') {
    const score = { average, count: reviews.length };
    const subcategories = Object.fromEntries(
      ['SERVICE', 'FRIENDLINESS', 'ROOM'].map((name) => [name, { ...score, presetOptions: [] }]));
    return { providerId: payload.providerId, overall: score, subcategories };
  }
  const from = Number(payload.cursor ?? 0);
  const to = from + (payload.limit ?? 10);
  return { items: reviews.slice(from, to), nextCursor: to < reviews.length ? String(to) : null };
}

async function onMessage({ topic, message }) {
  const request = JSON.parse(message.value.toString());
  const { type, correlationId, payload, attempt } = request;
  const key = message.key?.toString();
  if (topic === 'rs.cp.customer.request') {
    const data = { customerId: payload.customerId, membership: 'STANDARD', premiumUntil: null };
    await send('rs.cp.customer.response', key, 'membership.get.response', correlationId, { data }, attempt);
  } else if (topic === 'rs.cp.rating.request') {
    const data = ratingAnswer(request);
    await send('rs.cp.rating.response', key, type.replace('request', 'response'), correlationId, { data }, attempt);
  } else if (topic === 'rs.pp.booking.response') {
    waiting.get(correlationId)?.(payload);
  }
  console.log(topic, type, payload.status ?? '');
}

/** Sends a request to Booking Service and waits up to 20 seconds for the answer. */
async function ask(key, type, correlationId, payload) {
  let timer;
  const answer = new Promise((resolve, reject) => {
    waiting.set(correlationId, resolve);
    timer = setTimeout(() => reject(new Error(`no answer to ${type}`)), 20_000);
  });
  answer.catch(() => {});
  await send('rs.pp.booking.request', key, type, correlationId, payload);
  const { data, error } = await answer.finally(() => clearTimeout(timer));
  if (!data) throw new Error(`${type} was refused: ${JSON.stringify(error)}`);
  return data;
}

/** PP-08 (quote), then PP-04 (paid order). */
async function book({ room, 'check-in': checkIn, 'check-out': checkOut, name }) {
  const id = randomUUID().slice(0, 8);
  const quoteRequestId = `qr-${id}`;
  const orderId = `o-${id}`;
  const stay = { customerId: `c-${id}`, platformId: 'platform-14', roomId: room, checkIn, checkOut, quantity: 1, adults: 2, children: 0 };
  const quote = await ask(quoteRequestId, 'booking.quote.request', `quote-${id}`, { quoteRequestId, ...stay });
  const total = quote.totalAmount;
  const order = await ask(orderId, 'booking.create.request', `order-${id}`, {
    orderId, quoteId: quote.quoteId, quoteRequestId, ...stay,
    customerName: name, customerEmail: 'customer@example.com',
    providerId: quote.providerId, branchId: quote.branchId, membership: quote.membership, totalAmount: total,
    paymentProvider: 'PAYPAL', cpPaymentId: `pay-${id}`, paymentStatus: 'SUCCEEDED',
    captureReference: `capture-${id}`, merchantReference: orderId,
    baseAmount: total, gatewayAmount: total, fxQuoteId: null, fxRate: null,
    paidAt: new Date().toISOString(), idempotencyKey: `booking-${id}-v1`,
  });
  // A refused order is an answer too, with its reason inside (contract §4.5).
  if (order.error) throw new Error(`Order ${order.orderDecision}: ${JSON.stringify(order.error)}`);
  console.log(`Order ${order.orderDecision}: booking ${order.bookingId} is ${order.bookingStatus}`);
}

const admin = kafka.admin();
await admin.connect();
const existing = await admin.listTopics();
const missing = [...LISTEN, ...SEND].filter((topic) => !existing.includes(topic));
if (missing.length) await admin.createTopics({ topics: missing.map((topic) => ({ topic, numPartitions: 3 })) });
await admin.disconnect();

await producer.connect();
await consumer.connect();
await consumer.subscribe({ topics: LISTEN, fromBeginning: false });
const joined = new Promise((resolve) => consumer.on(consumer.events.GROUP_JOIN, resolve));
await consumer.run({ eachMessage: onMessage });
await joined;
await new Promise((resolve) => setTimeout(resolve, 1500)); // the first fetch sets where reading starts

async function stop(code) {
  await consumer.disconnect();
  await producer.disconnect();
  process.exit(code);
}
process.on('SIGINT', () => stop(0));
process.on('SIGTERM', () => stop(0));

console.log(`Playing the Customer Portal on ${broker}. Ctrl+C stops it.`);
if (options.room) await book(options).catch((error) => { console.error(error.message); return stop(1); });
