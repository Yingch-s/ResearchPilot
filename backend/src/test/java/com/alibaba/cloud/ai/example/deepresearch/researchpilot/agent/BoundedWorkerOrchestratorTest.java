package com.alibaba.cloud.ai.example.deepresearch.researchpilot.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.List;

import org.junit.jupiter.api.Test;

class BoundedWorkerOrchestratorTest {

	@Test
	void enforcesTotalCallBudgetAndKeepsPartialResults() {
		var first = new BoundedWorkerContract("one", "比较方法", List.of("a"), 2, Duration.ofSeconds(1), false);
		var second = new BoundedWorkerContract("two", "比较成本", List.of("b"), 2, Duration.ofSeconds(1), false);
		var third = new BoundedWorkerContract("three", "比较限制", List.of("c"), 2, Duration.ofSeconds(1), false);
		try (var orchestrator = new BoundedWorkerOrchestrator(2, 4)) {
			var result = orchestrator.execute(List.of(first, second, third),
					contract -> new EvidencePacketMerger.EvidencePacket(contract.workerId(), List.of(), List.of(),
							false));
			assertEquals(2, result.packets().size());
			assertEquals(List.of("three"), result.rejectedWorkers());
			assertEquals(4, result.reservedCalls());
		}
	}

	@Test
	void timesOutOneWorkerWithoutBlockingTheOther() {
		var slow = new BoundedWorkerContract("slow", "慢任务", List.of(), 1, Duration.ofMillis(20), false);
		try (var orchestrator = new BoundedWorkerOrchestrator(1, 1)) {
			var result = orchestrator.execute(List.of(slow), contract -> {
				Thread.sleep(100);
				return null;
			});
			assertTrue(result.packets().get(0).failed());
		}
	}

	@Test
	void propagatesCancellationToAllPendingWorkers() {
		var first = new BoundedWorkerContract("one", "一", List.of(), 1, Duration.ofSeconds(1), false);
		var second = new BoundedWorkerContract("two", "二", List.of(), 1, Duration.ofSeconds(1), false);
		try (var orchestrator = new BoundedWorkerOrchestrator(2, 2)) {
			var result = orchestrator.execute(List.of(first, second), contract -> {
				Thread.sleep(1000);
				return null;
			}, () -> true);
			assertEquals(2, result.packets().size());
			assertTrue(result.packets().stream().allMatch(EvidencePacketMerger.EvidencePacket::failed));
		}
	}

	@Test
	void rejectsLateCompletionsBehindSlowerWorkersAndForeignSources() {
		var slow = new BoundedWorkerContract("slow", "summary", List.of("a"), 1, Duration.ofSeconds(3), false);
		var late = new BoundedWorkerContract("late", "summary", List.of("b"), 1, Duration.ofMillis(40), false);
		var foreign = new BoundedWorkerContract("foreign", "summary", List.of("c"), 1, Duration.ofSeconds(3), false);
		try (var pool = new BoundedWorkerOrchestrator(3, 3)) {
			var result = pool.execute(List.of(slow, late, foreign), contract -> {
				var claims = List.of(new EvidencePacketMerger.Claim("finding", List.of("a"), "excerpt"));
				if (contract == slow)
					Thread.sleep(200);
				if (contract == late) {
					try {
						Thread.sleep(100);
					}
					catch (InterruptedException ignored) {
						// A provider can finish even after cancellation.
					}
					claims = List.of();
				}
				return new EvidencePacketMerger.EvidencePacket(contract.workerId(), claims, List.of(), false);
			});
			assertEquals(List.of(false, true, true), result.packets().stream().map(p -> p.failed()).toList());
		}
	}

	@Test
	void limitsConcurrentCallStartsAndStopsAfterLeaseLoss() {
		var active = new java.util.concurrent.atomic.AtomicBoolean(true);
		var budget = new com.alibaba.cloud.ai.example.deepresearch.researchpilot.run.StepCallBudget(4, active::get);
		long starts = java.util.stream.IntStream.range(0, 40).parallel().filter(i -> {
			try {
				budget.acquire(null);
				return true;
			}
			catch (IllegalStateException exhausted) {
				return false;
			}
		}).count();
		assertEquals(4, starts);
		var fresh = new com.alibaba.cloud.ai.example.deepresearch.researchpilot.run.StepCallBudget(4, active::get);
		org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class,
				() -> fresh.acquire(java.time.Instant.EPOCH));
		active.set(false);
		org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class, () -> fresh.acquire(null));
	}

}
