package com.chat.bot;

import com.chat.common.protocol.NetworkConstants;
import com.chat.grpc.CensorProto;
import com.chat.grpc.CensorServiceGrpc;
import io.grpc.Server;
import io.grpc.ServerBuilder;
import io.grpc.stub.StreamObserver;

import java.io.BufferedReader;
import java.io.FileReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class CensorBotServer {
    // Danh sách từ cấm sẽ được nạp từ file
    private static final List<String> BAD_WORDS = Collections.synchronizedList(new ArrayList<>());

    // Tên file chứa danh sách cấm (đặt ở thư mục gốc dự án)
    private static final String BANNED_FILE_PATH = "banned_words.txt";

    public static void main(String[] args) throws IOException, InterruptedException {
        Server server = start(resolvePort(args));
        try {
            server.awaitTermination();
        } finally {
            server.shutdownNow();
        }
    }

    public static Server start() throws IOException {
        return start(NetworkConstants.GRPC_PORT);
    }

    public static Server start(int port) throws IOException {
        int resolvedPort = port > 0 ? port : NetworkConstants.GRPC_PORT;
        BAD_WORDS.clear();
        loadBadWords();
        Server server = ServerBuilder.forPort(resolvedPort).addService(new CensorServiceImpl()).build();
        try {
            server.start();
            System.out.println("Censor Bot Server started on port " + resolvedPort);
            return server;
        } catch (IOException | RuntimeException e) {
            server.shutdownNow();
            throw e;
        }
    }

    private static int resolvePort(String[] args) {
        if (args != null && args.length > 0 && args[0] != null && !args[0].isBlank()) {
            try {
                return Integer.parseInt(args[0].trim());
            } catch (NumberFormatException ignored) {
            }
        }
        String envPort = System.getenv("CHAT_GRPC_PORT");
        if (envPort != null && !envPort.isBlank()) {
            try {
                return Integer.parseInt(envPort.trim());
            } catch (NumberFormatException ignored) {
            }
        }
        return NetworkConstants.GRPC_PORT;
    }

    // Hàm đọc file và xử lý định dạng JSON: "tu_khoa": 1,
    private static void loadBadWords() {
        System.out.println("Đang đọc file từ cấm: " + BANNED_FILE_PATH);
        try (BufferedReader br = new BufferedReader(new FileReader(BANNED_FILE_PATH, StandardCharsets.UTF_8))) {
            String line;

            // [CẬP NHẬT] Regex mới: Bắt nội dung trong cả dấu nháy kép (") và nháy đơn (')
            // Giải thích: ["'] nghĩa là " hoặc '. ([^"']+) nghĩa là lấy nội dung bên trong không chứa dấu nháy.
            Pattern pattern = Pattern.compile("[\"']([^\"']+)[\"']");

            while ((line = br.readLine()) != null) {
                Matcher matcher = pattern.matcher(line);
                while (matcher.find()) { // Dùng while để tìm tất cả các từ trong 1 dòng
                    String word = matcher.group(1); // Lấy từ khóa

                    if (word.length() < 2) continue; // Bỏ qua từ quá ngắn (1 ký tự) để tránh lọc nhầm

                    // 1. Thêm từ gốc
                    BAD_WORDS.add(word);

                    // 2. Thêm phiên bản thay thế dấu gạch dưới (nếu có)
                    if (word.contains("_")) {
                        BAD_WORDS.add(word.replace("_", " "));
                    }
                }
            }
        } catch (IOException e) {
            System.err.println("⚠️ CẢNH BÁO: Không tìm thấy file " + BANNED_FILE_PATH);
            // Thêm từ mặc định
            BAD_WORDS.add("dm");
            BAD_WORDS.add("chui");
        }
    }

    static class CensorServiceImpl extends CensorServiceGrpc.CensorServiceImplBase {
        @Override
        public void checkProfanity(CensorProto.TextRequest request, StreamObserver<CensorProto.ProfanityResponse> responseObserver) {
            String originalText = request.getText();
            String lowerCaseText = originalText.toLowerCase();
            List<String> detected = new ArrayList<>();
            boolean hasProfanity = false;

            for (String badWord : BAD_WORDS) {
                if (lowerCaseText.contains(badWord.toLowerCase())) {
                    hasProfanity = true;
                    detected.add(badWord);
                }
            }

            CensorProto.ProfanityResponse response = CensorProto.ProfanityResponse.newBuilder()
                    .setHasProfanity(hasProfanity)
                    .addAllDetectedWords(detected)
                    .build();

            responseObserver.onNext(response);
            responseObserver.onCompleted();
        }
    }
}
