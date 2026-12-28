// Copyright (c) 2026 Macrofocus GmbH
// Author: Luc Girardin <luc.girardin@macrofocus.com>
// SPDX-License-Identifier: Apache-2.0

// The common tests compute for tens of seconds in the browser without yielding, on the thread that also answers Karma:
// ParallelJoinsTest.sameJoins for 42 s and SpatialParallelTest.nearestJoins for 20 s in JavaScript (2026-12-23). Two
// minutes a test rather than Mocha's 2 s, and the browser not taken for disconnected meanwhile, as in highd and treemap:
// Karma gave up after 30 s without a message, and the 404 tests that followed did not run
config.client = config.client || {};
config.client.mocha = Object.assign(config.client.mocha || {}, { timeout: 120000 });
config.browserNoActivityTimeout = 600000;
config.pingTimeout = 600000;
config.browserDisconnectTimeout = 600000;
