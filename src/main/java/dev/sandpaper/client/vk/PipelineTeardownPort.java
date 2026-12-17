package dev.sandpaper.client.vk;

// Optional host hooks for teardown bound and logging.
public interface PipelineTeardownPort extends PortHost {

    long pipelineTeardownWaitMillis();

    void pipelineTeardownLog(String line);
}
