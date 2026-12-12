/*
 * Copyright (c) 2026 Ivan Kniazkov
 */

package com.kniazkov.webserver.impl;

import com.kniazkov.webserver.Options;
import com.kniazkov.webserver.Request;
import com.kniazkov.webserver.Server;

import org.junit.jupiter.api.Test;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Checks how the server attaches the connection peer to immutable requests.
 */
final class RequestRemoteAddressTest extends WorkerBaseTest {

    /**
     * Checks GET and POST over one connection while a second peer is active.
     *
     * @throws Exception
     *     if a socket or the server fails.
     */
    @Test
    void preservesPeerAcrossKeepAliveAndSeparatesConnections() throws Exception {
        final InetAddress primary = InetAddress.getByName("127.0.0.1");
        final InetAddress secondary = InetAddress.getByName("127.0.0.2");
        final Server server = start(primary);
        try (
            Socket first = connectTo(server, primary);
            Socket second = connectTo(server, secondary)
        ) {
            send(first, "GET /first?ip=192.0.2.1 HTTP/1.1\r\n"
                + "Host: localhost\r\n"
                + "Forwarded: for=192.0.2.2\r\n"
                + "X-Forwarded-For: 192.0.2.3\r\n\r\n");
            send(second, "GET /second HTTP/1.1\r\n"
                + "Host: localhost\r\nConnection: close\r\n\r\n");

            assertReply(first, "127.0.0.1 /first");
            assertReply(second, "127.0.0.2 /second");

            /*
             * The first connection must retain its peer after the second is served.
             */
            final String form = "ip=192.0.2.4";
            send(first, "POST /third?ip=192.0.2.5 HTTP/1.1\r\n"
                + "Host: localhost\r\nConnection: close\r\n"
                + "Content-Type: application/x-www-form-urlencoded\r\n"
                + "Content-Length: " + form.length() + "\r\n\r\n" + form);
            assertReply(first, "127.0.0.1 /third");
        } finally {
            server.stop();
        }
    }

    /**
     * Verifies that IPv6 is exposed without port or URI syntax.
     *
     * @throws Exception
     *     if a socket or the server fails.
     */
    @Test
    void reportsIpv6Peer() throws Exception {
        final InetAddress loopback = InetAddress.getByName("::1");
        try (ServerSocket probe = new ServerSocket()) {
            probe.bind(new InetSocketAddress(loopback, 0));
        } catch (SocketException exception) {
            assumeTrue(false, "IPv6 loopback unavailable: " + exception);
        }

        final Server server = start(loopback);
        try (Socket socket = connectTo(server, loopback)) {
            send(socket, "GET /ipv6 HTTP/1.1\r\n"
                + "Host: [::1]\r\nConnection: close\r\n\r\n");
            assertReply(socket, loopback.getHostAddress() + " /ipv6");
        } finally {
            server.stop();
        }
    }

    /**
     * Verifies that parsing from a test byte source does not invent a peer.
     *
     * @throws Exception
     *     if the request cannot be parsed.
     */
    @Test
    void reportsNoPeerForSocketlessRequests() throws Exception {
        final Request request = RequestParser.parse(
            new StringByteSource("GET / HTTP/1.1\r\nHost: localhost\r\n\r\n"),
            new Options.Builder().build()
        );
        assertTrue(request.getRemoteAddress().isEmpty());
    }

    /**
     * Starts a real server with a handler that reports the peer and path.
     *
     * @param address
     *     the loopback address to bind.
     * @return
     *     the running server.
     * @throws Exception
     *     if the server cannot be started.
     */
    private static Server start(final InetAddress address) throws Exception {
        return Server.start(
            new Options.Builder()
                .setBindAddress(address)
                .setPort(0)
                .setHandler((request, environment) -> environment.getResponseFactory()
                    .fromText(request.getRemoteAddress().orElseThrow().getHostAddress()
                        + " " + request.getPath().getPath())
                    .build())
                .build()
        );
    }

    /**
     * Connects while binding to a specific local peer address.
     *
     * @param server
     *     the running server.
     * @param peer
     *     the desired local address.
     * @return
     *     the connected socket.
     * @throws Exception
     *     if the connection fails.
     */
    private static Socket connectTo(final Server server, final InetAddress peer)
        throws Exception {
        final Socket socket = new Socket();
        try {
            socket.bind(new InetSocketAddress(peer, 0));
            socket.connect(new InetSocketAddress(server.getBindAddress(), server.getPort()), 5000);
            socket.setSoTimeout(5000);
            return socket;
        } catch (Exception exception) {
            socket.close();
            throw exception;
        }
    }

    /**
     * Verifies a successful response and its peer report.
     *
     * @param socket
     *     the client socket.
     * @param expected
     *     the expected response body.
     * @throws Exception
     *     if the response cannot be read.
     */
    private static void assertReply(final Socket socket, final String expected)
        throws Exception {
        final TestResponse response = readResponse(socket);
        assertEquals("HTTP/1.1 200 OK", response.statusLine());
        assertEquals(expected, response.text());
    }
}
