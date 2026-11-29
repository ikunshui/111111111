package com.winlator.deviceprofile;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 设备指纹采集。Android 侧实现需要 Context 与系统 API，留到接线阶段；
 * B1 只定义契约与一个可从 Map 构造的实现，便于自检。
 */
public interface FingerprintCollector {

    DeviceFingerprint collect();

    boolean isComplete(DeviceFingerprint fingerprint);

    final class FromMap implements FingerprintCollector {
        private final Map<String, String> facts;

        public FromMap(Map<String, String> facts) {
            this.facts = new LinkedHashMap<>(facts);
        }

        @Override
        public DeviceFingerprint collect() {
            return new DeviceFingerprint(facts, System.currentTimeMillis());
        }

        @Override
        public boolean isComplete(DeviceFingerprint fingerprint) {
            return fingerprint != null && fingerprint.isComplete();
        }
    }
}
