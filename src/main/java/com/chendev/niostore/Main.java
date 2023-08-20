package com.chendev.niostore;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.ServerSocket;
import java.net.Socket;

public class Main {
    public static void main(String[] args) throws IOException {
        ServerSocket serverSocket = new ServerSocket(6379);
        System.out.println("listening on port 6379");

        while (true) {
            Socket client = serverSocket.accept();
            System.out.println("client connected");

            BufferedReader reader = new BufferedReader(
                    new InputStreamReader(client.getInputStream()));

            String line;
            while ((line = reader.readLine()) != null) {
                System.out.println(line);
            }

            client.close();
        }
    }
}