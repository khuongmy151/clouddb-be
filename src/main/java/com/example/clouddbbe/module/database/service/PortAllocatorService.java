package com.example.clouddbbe.module.database.service;

import com.example.clouddbbe.module.database.repository.DatabaseRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.net.ServerSocket;
import java.util.HashSet;
import java.util.Set;

@Service
@RequiredArgsConstructor
public class PortAllocatorService {

    private final DatabaseRepository databaseRepository;
    private final Set<Integer> inFlightPorts = new HashSet<>();

    @Value("${app.docker.port-start:13306}")
    private int portStart;

    @Value("${app.docker.port-end:14305}")
    private int portEnd;

    public synchronized int reserveAvailablePort() {
        Set<Integer> usedInDb = databaseRepository.findAllActivePorts();

        for (int port = portStart; port <= portEnd; port++) {
            if (usedInDb.contains(port) || inFlightPorts.contains(port)) {
                continue;
            }
            if (isHostPortFree(port)) {
                inFlightPorts.add(port);
                return port;
            }
        }
        throw new IllegalStateException("Hệ thống đã hết port khả dụng (" + portStart + "-" + portEnd + ")");
    }

    public synchronized void releaseInFlightPort(int port) {
        inFlightPorts.remove(port);
    }

    private boolean isHostPortFree(int port) {
        try (ServerSocket socket = new ServerSocket(port)) {
            socket.setReuseAddress(true);
            return true;
        } catch (IOException e) {
            return false;
        }
    }
}