package com.alibaba.cloud.ai.example.deepresearch.researchpilot.run;

import java.time.Instant;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

/**
 * Bounds logical outbound operations for one claimed step, including reflection rounds.
 */
public final class StepCallBudget {

	public static final int DEFAULT_LIMIT = 16;

	private final AtomicInteger remaining;

	private final BooleanSupplier active;

	private final Runnable chargeRun;

	public StepCallBudget(int limit, BooleanSupplier active) {
		this(limit, active, () -> {
		});
	}

	public StepCallBudget(int limit, BooleanSupplier active, Runnable chargeRun) {
		this.chargeRun = chargeRun;
		this.remaining = new AtomicInteger(limit);
		this.active = active;
	}

	public void check(Instant deadline) {
		if (Thread.currentThread().isInterrupted() || (deadline != null && !Instant.now().isBefore(deadline))
				|| !active.getAsBoolean())
			throw new IllegalStateException("Research step is no longer active");
	}

	public void acquire(Instant deadline) {
		check(deadline);
		if (remaining.getAndUpdate(value -> Math.max(0, value - 1)) <= 0)
			throw new IllegalStateException("Research step call budget exhausted");
		chargeRun.run();
	}

}
