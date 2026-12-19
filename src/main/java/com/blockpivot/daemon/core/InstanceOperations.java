package com.blockpivot.daemon.core;

import java.io.IOException;
import java.util.concurrent.TimeUnit;

public final class InstanceOperations {
    private InstanceOperations() { }

    public static void refresh(InstanceRegistry.Instance instance) {
        synchronized (instance) {
            if (instance.lifecycle().state() == InstanceState.RUNNING && !instance.process().isRunning()) {
                instance.lifecycle().transition(InstanceState.STOPPING);
                instance.lifecycle().transition(InstanceState.STOPPED);
                // The child exited on its own; observers still need the terminal transition.
                Events.publish(RuntimeEvents.Kind.INSTANCE_STOPPED, instance.id(), "process-exited");
            }
        }
    }

    public static void start(InstanceRegistry.Instance instance) throws IOException {
        synchronized (instance) {
            refresh(instance);
            instance.lifecycle().transition(InstanceState.STARTING);
            try {
                instance.process().start(instance.workingDirectory());
                instance.lifecycle().transition(InstanceState.RUNNING);
                Events.publish(RuntimeEvents.Kind.INSTANCE_STARTED, instance.id(), null);
            } catch (IOException | RuntimeException e) {
                instance.lifecycle().recover(InstanceState.STARTING, InstanceState.STOPPED);
                Events.publish(RuntimeEvents.Kind.INSTANCE_STOP_FAILED, instance.id(), e.getClass().getSimpleName());
                throw e;
            }
        }
    }

    public static void stop(InstanceRegistry.Instance instance, long timeoutSeconds) throws InterruptedException {
        synchronized (instance) {
            refresh(instance);
            if (timeoutSeconds < 1 || timeoutSeconds > 300) throw new IllegalArgumentException("Invalid stop timeout");
            InstanceState state = instance.lifecycle().state();
            if (state == InstanceState.STOPPED) return;
            if (state != InstanceState.RUNNING) throw new IllegalStateException("Instance is not in a stoppable state");
            instance.lifecycle().transition(InstanceState.STOPPING);
            try {
                boolean stopped = instance.process().stopGracefully(timeoutSeconds, TimeUnit.SECONDS);
                if (!stopped) throw new IllegalStateException("Graceful stop timed out; process remains running");
                instance.lifecycle().transition(InstanceState.STOPPED);
                Events.publish(RuntimeEvents.Kind.INSTANCE_STOPPED, instance.id(), null);
            } catch (InterruptedException e) {
                instance.lifecycle().recover(InstanceState.STOPPING, instance.process().isRunning() ? InstanceState.RUNNING : InstanceState.STOPPED);
                Events.publish(RuntimeEvents.Kind.INSTANCE_STOP_FAILED, instance.id(), "interrupted");
                Thread.currentThread().interrupt();
                throw e;
            } catch (RuntimeException e) {
                instance.lifecycle().recover(InstanceState.STOPPING, instance.process().isRunning() ? InstanceState.RUNNING : InstanceState.STOPPED);
                Events.publish(RuntimeEvents.Kind.INSTANCE_STOP_FAILED, instance.id(), e.getClass().getSimpleName());
                throw e;
            }
        }
    }
}
