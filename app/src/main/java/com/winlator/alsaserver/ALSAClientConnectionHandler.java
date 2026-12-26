package com.winlator.alsaserver;

import com.winlator.deviceprofile.DeviceProfileFileLogger;
import com.winlator.xconnector.ConnectedClient;
import com.winlator.xconnector.ConnectionHandler;

public class ALSAClientConnectionHandler implements ConnectionHandler {
    private final ALSAClient.Options options;
    private final ALSAConnectionLimiter limiter = new ALSAConnectionLimiter();

    public ALSAClientConnectionHandler(ALSAClient.Options options) {
        this.options = options;
    }

    @Override
    public void handleNewConnection(ConnectedClient client) {
        DeviceProfileFileLogger.step("alsa client connected fd=" + client.fd);
        boolean admitted = limiter.acquire();
        ALSAClient alsaClient = new ALSAClient(options, admitted);
        client.setTag(alsaClient);
        if (!admitted) {
            DeviceProfileFileLogger.warn(DeviceProfileFileLogger.SESSION,
                "alsa client rejected fd=" + client.fd + " " + limiter.stats());
            return;
        }
        DeviceProfileFileLogger.step("alsa client created fd=" + client.fd
            + " " + limiter.stats());
        // 每 32 次连接打一行汇总，既能看出连接风暴，又不会把会话日志刷爆。
        if (limiter.total() % 32 == 0) {
            DeviceProfileFileLogger.step("alsa client stats " + limiter.stats());
        }
    }

    @Override
    public void handleConnectionShutdown(ConnectedClient client) {
        if (client.getTag() instanceof ALSAClient) {
            ALSAClient alsaClient = (ALSAClient) client.getTag();
            try {
                alsaClient.release();
            }
            finally {
                // release() 里 unmap 共享内存可能失败；名额无论如何都要归还。
                if (alsaClient.takeSlot()) limiter.release();
                client.setTag(null);
            }
        }
    }
}
