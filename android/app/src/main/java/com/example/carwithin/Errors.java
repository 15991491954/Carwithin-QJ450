package com.example.carwithin;

/** 把异常整理成一行可读文本：类型、消息、原因链、关键调用栈，便于直接贴进日志。 */
public final class Errors {
    private Errors() {}

    public static String text(Throwable error) {
        if (error == null) return "未知错误";
        StringBuilder builder = new StringBuilder();
        Throwable current = error;
        for (int depth = 0; current != null && depth < 4; depth++) {
            if (depth > 0) builder.append(" ← 由 ");
            builder.append(current.getClass().getName());
            String message = current.getMessage();
            if (message != null && !message.trim().isEmpty()) builder.append(": ").append(message.trim());
            current = current.getCause();
        }
        StackTraceElement[] frames = error.getStackTrace();
        if (frames != null && frames.length > 0) {
            builder.append(" @ ");
            int count = Math.min(frames.length, 3);
            for (int i = 0; i < count; i++) {
                if (i > 0) builder.append(" < ");
                StackTraceElement frame = frames[i];
                builder.append(frame.getClassName()).append('.').append(frame.getMethodName())
                        .append('(').append(frame.getFileName()).append(':').append(frame.getLineNumber()).append(')');
            }
        }
        return builder.toString();
    }
}
