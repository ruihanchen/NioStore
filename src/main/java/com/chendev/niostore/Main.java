package com.chendev.niostore;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.ArrayList;
import java.util.List;

public class Main {
    public static void main(String[] args) throws IOException {
        ServerSocket serverSocket = new ServerSocket(6379);
        System.out.println("listening on port 6379");

        while (true) {
            Socket client = serverSocket.accept();
            System.out.println("client connected");

            BufferedReader reader = new BufferedReader(
                    new InputStreamReader(client.getInputStream()));
            OutputStream out = client.getOutputStream();

            while (true) {
                String header = reader.readLine();
                if (header == null) break;

                int count = Integer.parseInt(header.substring(1));
                List<String> parts = new ArrayList<>();
                for (int i = 0; i < count; i++) {
                    reader.readLine(); // skip the length line
                    parts.add(reader.readLine());
                }

                // read the command name
                String command = parts.get(0).toUpperCase();
                System.out.println(command);

                if (command.equals("PING")) {
                    out.write("+PONG\r\n".getBytes());
                    out.flush();
                } else if (command.equals("ECHO")) {
                    String message = parts.get(1);
                    out.write(("$" + message.length() + "\r\n" + message + "\r\n").getBytes());
                    out.flush();
                } else {
                    out.write("-ERR unknown command\r\n".getBytes());
                    out.flush();
                }
            }

            client.close();
        }
    }
}