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
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** PostgreSQL lease expiry, process death and stale attempt fencing. */
class ChaosWorkerDeathIT {

	private static JdbcTemplate jdbc;

	private final List<UUID> fixtures = new java.util.ArrayList<>();

	private static RpRunService runService;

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
		runService = new RpRunService(jdbc, new RpEventLogger("./target/rp-events-chaos"));
	}

	@AfterEach
	void clean() {
		for (UUID id : fixtures)
			jdbc.update("DELETE FROM rp_runs WHERE id = ?", id);
	}

	@Test
	void deadWorkerRunIsRecoverable() {
		UUID runId = UUID.randomUUID();
		fixtures.add(runId);
		jdbc.update("""
				INSERT INTO rp_runs (id, thread_id, query, status, created_at, lease_until, owner_user_id)
				VALUES (?, 'chaos-1', 'q', 'RESEARCHING', now(), now() - interval '5 minutes', ?)
				""", runId, adminOwner());
		// 孤儿 RUNNING 步骤（旧 worker 死前未提交）
		jdbc.update("""
				INSERT INTO rp_run_steps (run_id, step_index, step_id, status, active_attempt_id)
				VALUES (?, 0, 'chaos-step-0', 'RUNNING', ?)
				""", runId, UUID.randomUUID());

		// 1) recoveryScan 识别可接管
		List<Map<String, Object>> recovered = runService.recoveryScan();
		assertTrue(recovered.stream().anyMatch(r -> String.valueOf(r.get("id")).equalsIgnoreCase(runId.toString())),
				"租约过期的 RESEARCHING run 应被识别为可恢复");

		// 2) 模拟新 worker 接管：先拿租约，再开 attempt+1 执行段（幂等键隔离旧 attempt）
		String newWorker = "chaos-new-worker:" + UUID.randomUUID();
		assertTrue(runService.acquireLease(runId, newWorker, java.time.Duration.ofSeconds(30)), "接管者应能拿到过期租约");
		UUID attemptId = runService.startResearchSegment(runId, java.time.Duration.ofSeconds(1200),
				java.time.Duration.ofSeconds(120), newWorker);
		assertTrue(attemptId != null);

		// 3) 旧 attempt 的迟到提交走真实生产守卫 commitStep —— 必须被拒
		UUID oldAttempt = jdbc.queryForObject(
				"SELECT active_attempt_id FROM rp_run_steps WHERE run_id = ? AND step_index = 0", UUID.class, runId);
		assertTrue(oldAttempt != null);
		boolean lateCommitted = runService.commitStep(runId, 0, oldAttempt, StepStatus.COMPLETED, "旧 worker 迟到结果",
				"chaos-old-worker:" + oldAttempt);
		assertFalse(lateCommitted, "旧 attempt 的迟到提交必须被 commitStep 条件更新拒绝");
		// 新 attempt 的合法提交成功
		assertTrue(runService.claimStep(runId, 0, attemptId, newWorker), "新 worker 应能认领孤儿步骤");
		assertTrue(runService.commitStep(runId, 0, attemptId, StepStatus.COMPLETED, "新 worker 结果", newWorker),
				"当前 attempt 的提交应被接受");
	}

	@Test
	void killedProcessCanBeReplacedWithoutOverwritingCompletedWork(
			@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) throws Exception {
		UUID run = UUID.randomUUID();
		fixtures.add(run);
		jdbc.update("INSERT INTO rp_runs (id, thread_id, query, status) VALUES (?, ?, 'q', 'RESEARCHING')", run,
				"chaos-" + run);
		for (int i = 0; i < 2; i++)
			jdbc.update("INSERT INTO rp_run_steps (run_id, step_index, step_id, status) VALUES (?, ?, ?, 'PENDING')",
					run, i, "s" + i);
		var ready = dir.resolve("ready");
		String javaBin = java.nio.file.Path.of(System.getProperty("java.home"), "bin", "java").toString();
		var classpathFile = dir.resolve("classpath.args");
		String classpath = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
		java.nio.file.Files.writeString(classpathFile, "-cp\n\"" + classpath.replace("\\", "/") + "\"\n");
		Process worker = new ProcessBuilder(javaBin, "@" + classpathFile, LeaseHolder.class.getName(),
				TestDatabase.url(), run.toString(), ready.toString())
			.redirectErrorStream(true)
			.redirectOutput(dir.resolve("worker.log").toFile())
			.start();
		try {
			long end = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(30);
			while (worker.isAlive() && !java.nio.file.Files.exists(ready) && System.nanoTime() < end)
				Thread.sleep(25);
			assertTrue(java.nio.file.Files.exists(ready), () -> "Lease holder did not finish setup");
		}
		finally {
			worker.destroyForcibly();
			assertTrue(worker.waitFor(5, java.util.concurrent.TimeUnit.SECONDS));
		}
		UUID oldAttempt = UUID.fromString(java.nio.file.Files.readString(ready));
		var lease = java.time.Duration.ofSeconds(10);
		long end = System.nanoTime() + lease.toNanos();
		boolean acquired = false;
		while (!acquired && System.nanoTime() < end) {
			acquired = runService.acquireLease(run, "replacement", lease);
			if (!acquired)
				Thread.sleep(50);
		}
		assertTrue(acquired);
		UUID next = runService.startResearchSegment(run, lease, java.time.Duration.ZERO, "replacement");
		assertTrue(runService.claimStep(run, 1, next, "replacement"));
		assertFalse(runService.chargeResearchCall(run, "first", 1, oldAttempt, 2));
		assertTrue(runService.chargeResearchCall(run, "replacement", 1, next, 2));
		assertFalse(runService.chargeResearchCall(run, "replacement", 1, next, 2));
		assertFalse(runService.commitStep(run, 1, oldAttempt, StepStatus.COMPLETED, "stale", "replacement"));
		assertFalse(runService.commitStep(run, 1, next, StepStatus.COMPLETED, "stale", "first"));
		var artifacts = new RpStepArtifactService(jdbc, new com.fasterxml.jackson.databind.ObjectMapper());
		var tx = new org.springframework.transaction.support.TransactionTemplate(
				new org.springframework.jdbc.datasource.DataSourceTransactionManager(jdbc.getDataSource()));
		tx.executeWithoutResult(status -> {
			artifacts.saveSummary(run, 1, next, "replacement", "query", "fresh");
			artifacts.saveSummary(run, 1, oldAttempt, "first", "query", "stale");
		});
		org.junit.jupiter.api.Assertions.assertEquals("fresh", jdbc.queryForObject(
				"SELECT payload->>'summary' FROM rp_run_step_artifacts WHERE run_id = ?", String.class, run));
		assertTrue(runService.commitStep(run, 1, next, StepStatus.COMPLETED, "restored", "replacement"));
		org.junit.jupiter.api.Assertions.assertEquals(List.of("saved", "restored"), jdbc
			.queryForList("SELECT result FROM rp_run_steps WHERE run_id = ? ORDER BY step_index", String.class, run));
	}

	public static class LeaseHolder {

		public static void main(String[] args) throws Exception {
			var db = new JdbcTemplate(new DriverManagerDataSource(args[0], "researchpilot", "researchpilot"));
			var runs = new RpRunService(db, new RpEventLogger("./target/lease-test-events"));
			UUID run = UUID.fromString(args[1]);
			var lease = java.time.Duration.ofSeconds(3);
			if (!runs.acquireLease(run, "first", lease))
				throw new IllegalStateException("Lease unavailable");
			var attempt = runs.startResearchSegment(run, java.time.Duration.ofMinutes(2), lease, "first");
			if (!runs.claimStep(run, 0, attempt, "first")
					|| !runs.commitStep(run, 0, attempt, StepStatus.COMPLETED, "saved", "first")
					|| !runs.claimStep(run, 1, attempt, "first"))
				throw new IllegalStateException("Claim failed");
			if (!runs.chargeResearchCall(run, "first", 1, attempt, 2))
				throw new IllegalStateException("Initial budget unavailable");
			var ready = java.nio.file.Path.of(args[2]);
			var marker = java.nio.file.Files.writeString(ready.resolveSibling("attempt"), attempt.toString());
			java.nio.file.Files.move(marker, ready);
			while (runs.heartbeat(run, "first", lease))
				Thread.sleep(500);
		}

	}

	private Object adminOwner() {
		return jdbc.queryForObject("SELECT id FROM rp_users WHERE username = 'admin'", UUID.class);
	}

}
