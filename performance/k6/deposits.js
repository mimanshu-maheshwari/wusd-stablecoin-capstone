import http from 'k6/http';
import { check } from 'k6';
import { Counter, Rate, Trend } from 'k6/metrics';
import exec from 'k6/execution';

const profiles = {
    smoke:       { rate: 1,   duration: '10s',  preAllocatedVUs: 2,   maxVUs: 4 },
    warmup:      { rate: 10,  duration: '60s',  preAllocatedVUs: 10,  maxVUs: 20 },
    baseline:    { rate: 10,  duration: '60s',  preAllocatedVUs: 10,  maxVUs: 20 },
    moderate:    { rate: 50,  duration: '120s', preAllocatedVUs: 25,  maxVUs: 100 },
    burst:       { rate: 200, duration: '30s',  preAllocatedVUs: 100, maxVUs: 400 },
    sustained:   { rate: 200, duration: '300s', preAllocatedVUs: 100, maxVUs: 400 },
    degradation: { rate: 200, duration: '60s',  preAllocatedVUs: 100, maxVUs: 400 },
};

const profileName = __ENV.PROFILE || 'smoke';
const profile = profiles[profileName];

if (!profile) {
    throw new Error(`Unknown performance profile: ${profileName}`);
}

const runId = __ENV.RUN_ID;
const bankUrl = __ENV.BANK_URL || 'http://localhost:8090';
const bankToken = __ENV.BANK_OPERATION_TOKEN || 'local-dev-bank-operation-token-0123456789';
const wallet = __ENV.TEST_WALLET || '0x1111111111111111111111111111111111111111';

if (!runId || !/^[A-Za-z0-9-]{1,60}$/.test(runId)) {
    throw new Error('RUN_ID must contain 1-60 letters, numbers or hyphens');
}

if (__ENV.CONFIRM_DISPOSABLE_ENV !== 'yes') {
    throw new Error('Set CONFIRM_DISPOSABLE_ENV=yes only for a disposable development environment');
}

if (!/^0x[0-9a-fA-F]{40}$/.test(wallet)) {
    throw new Error('TEST_WALLET must be a valid Ethereum address');
}

const accepted = new Counter('deposit_accepted');
const rejected = new Counter('deposit_rejected');
const uncertain = new Counter('deposit_uncertain');
const acceptanceRate = new Rate('deposit_acceptance_rate');
const acceptanceLatency = new Trend('deposit_acceptance_latency', true);

export const options = {
    scenarios: {
        deposits: {
            executor: 'constant-arrival-rate',
            rate: profile.rate,
            timeUnit: '1s',
            duration: profile.duration,
            preAllocatedVUs: profile.preAllocatedVUs,
            maxVUs: profile.maxVUs,
            gracefulStop: '15s',
        },
    },
    discardResponseBodies: false,
    summaryTrendStats: ['avg', 'min', 'med', 'p(95)', 'p(99)', 'p(99.9)', 'max'],
    thresholds: {
        dropped_iterations: ['count==0'],
        deposit_acceptance_rate: ['rate==1'],
        deposit_uncertain: ['count==0'],
        http_req_duration: ['p(95)<500', 'p(99)<1000'],
    },
};

export default function () {
    const iteration = exec.scenario.iterationInTest;
    const depositId = `PERF-${runId}-${iteration}`;

    const payload = JSON.stringify({
        depositId,
        userId: `PERF-USER-${iteration % 1000}`,
        walletAddress: wallet,
        amount: 1.00,
        currency: 'USD',
    });

    const response = http.post(`${bankUrl}/api/v1/fiat-deposits`, payload, {
        headers: {
            'Content-Type': 'application/json',
            Authorization: `Bearer ${bankToken}`,
        },
        timeout: '10s',
        redirects: 0,
        tags: {
            name: 'bank-deposit',
            profile: profileName,
        },
    });

    let body = null;

    try {
        body = response.json();
    } catch (_) {
        // An invalid or unavailable response is not proof that the deposit was not committed.
    }

    const validResponse = (response.status === 200 || response.status === 201)
        && body !== null
        && body.depositId === depositId
        && typeof body.bankReceiptId === 'string'
        && body.bankReceiptId.length > 0;

    check(response, {
        'bank returned matching deposit receipt': () => validResponse,
    });

    acceptanceRate.add(validResponse);
    accepted.add(validResponse ? 1 : 0);
    acceptanceLatency.add(response.timings.duration);

    if (validResponse) {
        rejected.add(0);
        uncertain.add(0);
        return;
    }

    const definiteRejection = [400, 401, 403, 409, 422].includes(response.status);

    rejected.add(definiteRejection ? 1 : 0);
    uncertain.add(definiteRejection ? 0 : 1);

    console.error(JSON.stringify({
        depositId,
        status: response.status,
        outcome: definiteRejection ? 'REJECTED' : 'UNCERTAIN',
    }));
}
