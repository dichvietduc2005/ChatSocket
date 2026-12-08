package com.chat.common.protocol;

public final class NetworkWorker {
    private NetworkWorker() {
    }

    public static void awaitExit(Thread worker) {
        if (worker == Thread.currentThread()) {
            return;
        }
        boolean interrupted = false;
        try {
            while (worker.isAlive()) {
                try {
                    worker.join();
                } catch (InterruptedException e) {
                    interrupted = true;
                }
            }
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }
}