package com.alibaba.cloud.ai.example.deepresearch.researchpilot.agent;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

/**
 * Runs independent workers with a hard concurrency, call, timeout and cancel boundary.
 */
public final class BoundedWorkerOrchestrator implements AutoCloseable {

	@FunctionalInterface
	public interface Worker {

		EvidencePacketMerger.EvidencePacket execute(BoundedWorkerContract contract) throws Exception;

	}

	private final ExecutorService executor;

	private final int maxCalls;

	public BoundedWorkerOrchestrator(int maxConcurrency, int maxCalls) {
		if (maxConcurrency < 1 || maxConcurrency > 16 || maxCalls < 1 || maxCalls > 100) {
			throw new IllegalArgumentException("并发数必须为 1-16，总调用预算必须为 1-100");
		}
		this.maxCalls = maxCalls;
		this.executor = Executors.newFixedThreadPool(maxConcurrency, runnable -> {
			Thread thread = new Thread(runnable, "rp-bounded-worker");
			thread.setDaemon(true);
			return thread;
		});
	}

	public Result execute(List<BoundedWorkerContract> contracts, Worker worker) {
		return execute(contracts, worker, () -> false);
	}

	/** Execute with a caller-owned stop signal (pause/stop/cancel). */
	public Result execute(List<BoundedWorkerContract> contracts, Worker worker, BooleanSupplier cancelled) {
		if (contracts == null || contracts.isEmpty()) {
			var merged = EvidencePacketMerger.merge(List.of());
			return new Result(List.of(), List.of(), 0, merged, List.of());
		}
		List<BoundedWorkerContract> accepted = new ArrayList<>();
		List<String> rejected = new ArrayList<>();
		int reserved = 0;
		for (BoundedWorkerContract contract : contracts) {
			if (contract == null || reserved + contract.maxCalls() > maxCalls) {
				if (contract != null) {
					rejected.add(contract.workerId());
				}
				continue;
			}
			accepted.add(contract);
			reserved += contract.maxCalls();
		}
		var completed = new java.util.concurrent.ExecutorCompletionService<EvidencePacketMerger.EvidencePacket>(
				executor);
		var pending = new java.util.HashMap<Future<EvidencePacketMerger.EvidencePacket>, Integer>();
		var packets = new ArrayList<>(accepted.stream().map(BoundedWorkerOrchestrator::failed).toList());
		long[] deadlines = new long[accepted.size()];
		try {
			for (int i = 0; i < accepted.size(); i++) {
				var contract = accepted.get(i);
				long deadline = System.nanoTime() + contract.timeout().toNanos();
				deadlines[i] = deadline;
				pending.put(completed.submit(() -> {
					if (System.nanoTime() >= deadline || (cancelled != null && cancelled.getAsBoolean()))
						return failed(contract);
					var packet = worker.execute(contract);
					return System.nanoTime() < deadline && validPacket(contract, packet) ? packet : failed(contract);
				}), i);
			}
			while (!pending.isEmpty() && (cancelled == null || !cancelled.getAsBoolean())) {
				long now = System.nanoTime();
				long wait = TimeUnit.MILLISECONDS.toNanos(50);
				var iterator = pending.entrySet().iterator();
				while (iterator.hasNext()) {
					var entry = iterator.next();
					long remaining = deadlines[entry.getValue()] - now;
					if (remaining <= 0 && entry.getKey().cancel(true)) {
						iterator.remove();
					}
					else if (remaining > 0) {
						wait = Math.min(wait, remaining);
					}
				}
				if (pending.isEmpty())
					break;
				var future = completed.poll(wait, TimeUnit.NANOSECONDS);
				Integer index = pending.remove(future);
				if (index != null) {
					try {
						packets.set(index, future.get());
					}
					catch (ExecutionException | java.util.concurrent.CancellationException ignored) {
						// The result slot already records a failed worker.
					}
				}
			}
		}
		catch (InterruptedException interrupted) {
			Thread.currentThread().interrupt();
		}
		finally {
			pending.keySet().forEach(future -> future.cancel(true));
		}
		var merged = EvidencePacketMerger.merge(packets);
		return new Result(List.copyOf(packets), List.copyOf(rejected), reserved, merged,
				EvidencePacketReviewer.review(merged));
	}

	private boolean validPacket(BoundedWorkerContract contract, EvidencePacketMerger.EvidencePacket packet) {
		return packet != null && contract.workerId().equals(packet.workerId())
				&& packet.claims().stream().allMatch(claim -> contract.sourceIds().containsAll(claim.sourceIds()));
	}

	private static EvidencePacketMerger.EvidencePacket failed(BoundedWorkerContract contract) {
		return new EvidencePacketMerger.EvidencePacket(contract.workerId(), List.of(), List.of(), true);
	}

	@Override
	public void close() {
		executor.shutdownNow();
	}

	public record Result(List<EvidencePacketMerger.EvidencePacket> packets, List<String> rejectedWorkers,
			int reservedCalls, EvidencePacketMerger.MergeResult merged,
			List<EvidencePacketReviewer.ReviewFlag> reviewFlags) {
	}

}
