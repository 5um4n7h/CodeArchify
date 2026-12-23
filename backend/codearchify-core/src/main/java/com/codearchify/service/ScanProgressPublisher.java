package com.codearchify.service;

import com.codearchify.dto.ScanProgressEvent;

public interface ScanProgressPublisher {
    void sendProgress(ScanProgressEvent event);
}
