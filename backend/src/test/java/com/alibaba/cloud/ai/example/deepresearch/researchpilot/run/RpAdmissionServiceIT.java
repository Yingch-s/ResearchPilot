/*
 * Copyright 2024-2025 the original author or authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.alibaba.cloud.ai.example.deepresearch.researchpilot.run;

import com.alibaba.cloud.ai.example.deepresearch.TestDatabase;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Admission and queue ordering against PostgreSQL transaction locks. */
class RpAdmissionServiceIT {

	private static JdbcTemplate jdbc;

	private final List<UUID> fixtures = new java.util.ArrayList<>();

	private static TransactionTemplate tx;

	@BeforeAll
	static void setup() {
		DriverManagerDataSource ds;
		try {
			ds = new DriverManagerDataSource(TestDatabase.url(), "researchpilot", "researchpilot");
			jdbc = new JdbcTemplate(ds);
			jdbc.execute("SELECT 1");
		}
		catch (Exception e) {
			Assumptions.assumeTrue(false, "测试库不可用: " + e.getMessage());
			return;
		}
		tx = new TransactionTemplate(new DataSourceTransactionManager(ds));
	}

	@AfterEach
	void clean() {
		for (UUID id : fixtures)
			jdbc.update("DELETE FROM rp_runs WHERE id = ?", id);
	}

	private RpAdmissionService service(int activeLimit, int queueLimit) {
		return new RpAdmissionService(jdbc, null, activeLimit, queueLimit);
	}

	private UUID insertRun(String status) {
		UUID id = UUID.randomUUID();
		fixtures.add(id);
		jdbc.update("""
				INSERT INTO rp_runs (id, thread_id, query, status, created_at)
				VALUES (?, ?, 'q', ?, now())
				""", id, "admit-it-" + id, status);
		return id;
	}

	private static int activeCount() {
		Integer n = jdbc.queryForObject("""
				SELECT count(*) FROM rp_runs WHERE status IN ('RESEARCHING','VERIFYING','FINALIZING')
				""", Integer.class);
		return n == null ? 0 : n;
	}

	private RpAdmissionService.AdmitDecision admit(RpAdmissionService service, UUID runId) {
		return tx.execute(s -> service.tryAdmit(runId));
	}

	private List<UUID> promote(RpAdmissionService service, int max) {
		return tx.execute(s -> service.promoteNext(max));
	}

	@Test
	void slotFreeAdmitsDirectly() {
		int baseline = activeCount();
		RpAdmissionService admission = service(baseline + 1, 10);
		UUID run = insertRun("PLANNING");
		assertEquals(RpAdmissionService.AdmitDecision.STARTED, admit(admission, run));
		assertEquals("RESEARCHING", jdbc.queryForObject("SELECT status FROM rp_runs WHERE id = ?", String.class, run));
	}

	@Test
	void fullEnqueues() {
		insertRun("RESEARCHING");
		RpAdmissionService admission = service(activeCount(), 10); // 已满载
		UUID run = insertRun("PLANNING");
		assertEquals(RpAdmissionService.AdmitDecision.QUEUED, admit(admission, run));
		assertEquals("QUEUED", jdbc.queryForObject("SELECT status FROM rp_runs WHERE id = ?", String.class, run));
	}

	@Test
	void queueFullThrows() {
		insertRun("RESEARCHING");
		int baseline = activeCount();
		RpAdmissionService admission = service(baseline, 0); // 满载且队列容量 0
		UUID run = insertRun("PLANNING");
		RpAdmissionQueueFullException e = assertThrows(RpAdmissionQueueFullException.class,
				() -> admit(admission, run));
		assertEquals(baseline, e.stats().active());
		assertEquals("PLANNING", jdbc.queryForObject("SELECT status FROM rp_runs WHERE id = ?", String.class, run));
	}

	@Test
	void concurrentAdmitNeverExceedsLimit() throws Exception {
		int limit = activeCount() + 2;
		RpAdmissionService admission = service(limit, 20);
		List<UUID> runs = new java.util.ArrayList<>();
		for (int i = 0; i < 10; i++) {
			runs.add(insertRun("PLANNING"));
		}
		ExecutorService pool = Executors.newFixedThreadPool(10);
		var start = new java.util.concurrent.CountDownLatch(1);
		try {
			var futures = runs.stream().map(id -> pool.submit(() -> {
				var instance = service(limit, 20);
				start.await();
				return instance.tryAdmit(id);
			})).toList();
			start.countDown();
			int started = 0;
			for (var future : futures) {
				if (future.get(15, java.util.concurrent.TimeUnit.SECONDS) == RpAdmissionService.AdmitDecision.STARTED)
					started++;
			}
			assertEquals(2, started);
			assertEquals(limit, activeCount());
			assertEquals(8, admission.stats().queued());
		}
		finally {
			pool.shutdownNow();
		}
	}

	@Test
	void promoteFifo() {

		UUID occupier = insertRun("RESEARCHING");
		RpAdmissionService admission = service(activeCount(), 10); // 已满载
		UUID q1 = insertRun("PLANNING");
		UUID q2 = insertRun("PLANNING");
		// created_at 显式错开，保证 FIFO 判定的确定性（now() 同事务同秒不稳）
		jdbc.update("UPDATE rp_runs SET created_at = now() - interval '2 seconds' WHERE id = ?", q1);
		jdbc.update("UPDATE rp_runs SET created_at = now() - interval '1 seconds' WHERE id = ?", q2);
		assertEquals(RpAdmissionService.AdmitDecision.QUEUED, admit(admission, q1));
		assertEquals(RpAdmissionService.AdmitDecision.QUEUED, admit(admission, q2));
		// 释放槽位：最老的 QUEUED（q1）先被提升
		jdbc.update("DELETE FROM rp_runs WHERE id = ?", occupier);
		UUID newcomer = insertRun("PLANNING");
		jdbc.update("UPDATE rp_runs SET created_at = now() - interval '1 day' WHERE id = ?", newcomer);
		assertEquals(RpAdmissionService.AdmitDecision.QUEUED, admit(service(activeCount() + 1, 10), newcomer));
		List<UUID> promoted = promote(admission, 1);
		assertEquals(1, promoted.size());
		assertEquals(q1, promoted.get(0));
		assertEquals("RESEARCHING", jdbc.queryForObject("SELECT status FROM rp_runs WHERE id = ?", String.class, q1));
		// 已提升后队列只剩 q2，且槽位已被 q1 占用
		assertTrue(promote(admission, 5).isEmpty());
	}

	@Test
	void cancelledAndTiedQueueEntriesAreHandledDeterministically() {
		var busy = insertRun("RESEARCHING");
		var admission = service(activeCount(), 3);
		var ids = List.of(insertRun("PLANNING"), insertRun("PLANNING"), insertRun("PLANNING"));
		for (var id : ids) {
			assertEquals(RpAdmissionService.AdmitDecision.QUEUED, admission.tryAdmit(id));
			jdbc.update("UPDATE rp_runs SET created_at = '2000-01-01', queued_at = '2000-01-02' WHERE id = ?", id);
		}
		jdbc.update("UPDATE rp_runs SET status = 'CANCELLED' WHERE id = ?", ids.get(0));
		jdbc.update("DELETE FROM rp_runs WHERE id = ?", busy);
		var expected = ids.subList(1, 3).stream().map(UUID::toString).sorted().toList();
		assertEquals(expected.get(0), admission.promoteNext(1).get(0).toString());
		assertThrows(IllegalStateException.class, () -> admission.tryAdmit(ids.get(0)));
	}

	@Test
	void terminalRunCannotBeRevivedByAdmission() {

		RpAdmissionService admission = service(activeCount() + 1, 10);
		UUID run = insertRun("CANCELLED");
		assertThrows(IllegalStateException.class, () -> admit(admission, run));
		assertEquals("CANCELLED", jdbc.queryForObject("SELECT status FROM rp_runs WHERE id = ?", String.class, run));
	}

	@Test
	void admissionOffStillTransitionsToResearching() {

		RpAdmissionService admission = service(0, 0);
		UUID run = insertRun("PLANNING");
		assertEquals(RpAdmissionService.AdmitDecision.STARTED, admit(admission, run));
		assertEquals("RESEARCHING", jdbc.queryForObject("SELECT status FROM rp_runs WHERE id = ?", String.class, run));
	}

	@Test
	void queueFullDoesNotPoisonOuterTransaction() {
		insertRun("RESEARCHING");

		RpAdmissionService admission = service(activeCount(), 0); // 满载且队列容量 0
		UUID run = insertRun("PLANNING");
		// 模拟 continue/branch 的外层事务：事务内先写标记行，捕获 QueueFull 后正常返回
		UUID marker = UUID.randomUUID();
		fixtures.add(marker);
		tx.execute(s -> {
			jdbc.update(
					"INSERT INTO rp_runs (id, thread_id, query, status, created_at) VALUES (?, ?, 'marker', 'CANCELLED', now())",
					marker, "admit-it-marker-" + marker);
			try {
				admission.tryAdmit(run);
			}
			catch (RpAdmissionQueueFullException ignored) {
				// 调用方捕获并映射 429 —— 外层事务不应被标记 rollback-only
			}
			return null;
		});
		// 外层提交成功 → 标记行仍在
		assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM rp_runs WHERE id = ?", Integer.class, marker));
	}

	@Test
	void retryFailedStepQueuesInsteadOfDirectStart() {

		UUID run = UUID.randomUUID();
		fixtures.add(run);
		jdbc.update(
				"INSERT INTO rp_runs (id, thread_id, query, status, created_at) VALUES (?, ?, 'q', 'FAILED', now())",
				run, "admit-it-retry-" + run);
		jdbc.update("INSERT INTO rp_run_steps (run_id, step_index, step_id, status) VALUES (?, 0, 'step-0', 'FAILED')",
				run);
		RpRunService runService = new RpRunService(jdbc, new RpEventLogger("./target/rp-events-admission-it"));
		assertTrue(runService.retryFailedStep(run, 0));
		assertEquals("QUEUED", jdbc.queryForObject("SELECT status FROM rp_runs WHERE id = ?", String.class, run));
	}

	@Test
	void statsReflectsCurrentState() {
		int baseline = activeCount();
		RpAdmissionService admission = service(baseline + 3, 7);
		RpAdmissionService.AdmissionStats stats = admission.stats();
		assertEquals(baseline, stats.active());
		assertEquals(baseline + 3, stats.activeLimit());
		assertEquals(7, stats.queueLimit());
	}

}
