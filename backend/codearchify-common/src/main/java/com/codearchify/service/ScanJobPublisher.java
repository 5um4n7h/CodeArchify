package com.codearchify.service;

import com.codearchify.dto.ScanJobMessage;

public interface ScanJobPublisher {
    void publish(ScanJobMessage message);
}
