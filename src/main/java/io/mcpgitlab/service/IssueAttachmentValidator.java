package io.mcpgitlab.service;

import io.mcpgitlab.dto.IssueAttachment;
import io.mcpgitlab.service.GitLabServiceBase.GitLabException;

import java.util.Base64;
import java.util.Locale;
import java.util.Set;

final class IssueAttachmentValidator {

    static final int MAX_FILES = 5;

    private static final int MAX_FILE_BYTES = 10 * 1024 * 1024;

    private static final int MAX_BASE64_LENGTH = ((MAX_FILE_BYTES + 2) / 3) * 4;

    private static final int MAX_TOTAL_BYTES = 20 * 1024 * 1024;

    private static final int MAX_NAME_LENGTH = 255;

    private static final Set<String> BINARY_EXTENSIONS = Set.of("png", "jpg", "jpeg", "gif", "webp", "pdf");

    private static final Set<String> TEXT_EXTENSIONS =
            Set.of("txt", "md", "markdown", "csv", "json", "xml", "xsd");

    private IssueAttachmentValidator() {
    }

    static IssueAttachment[] validate(IssueAttachment[] attachments) {
        if (attachments == null || attachments.length == 0) {
            return null;
        }
        if (attachments.length > MAX_FILES) {
            throw new GitLabException("VALIDATION_ERROR", "attachments: at most " + MAX_FILES + " files allowed");
        }
        int total = 0;
        for (int index = 0; index < attachments.length; index++) {
            total += validateOne(attachments[index], index + 1);
            if (total > MAX_TOTAL_BYTES) {
                throw new GitLabException("VALIDATION_ERROR",
                        "attachments: combined size exceeds " + (MAX_TOTAL_BYTES / 1024 / 1024) + " MiB");
            }
        }
        return attachments;
    }

    private static int validateOne(IssueAttachment attachment, int number) {
        if (attachment == null) {
            throw new GitLabException("VALIDATION_ERROR",
                    "attachments[" + (number - 1) + "]: file is required");
        }
        String fileName = attachment.fileName();
        if (fileName == null || fileName.isBlank()) {
            throw new GitLabException("VALIDATION_ERROR",
                    "attachments[" + (number - 1) + "]: fileName is required");
        }
        validateName(fileName, number);
        int size = validateContent(attachment, fileName, number);
        if (size > MAX_FILE_BYTES) {
            throw new GitLabException("VALIDATION_ERROR",
                    "attachments[" + (number - 1) + "]: file " + fileName + " exceeds "
                            + (MAX_FILE_BYTES / 1024 / 1024) + " MiB");
        }
        return size;
    }

    private static void validateName(String fileName, int number) {
        if (fileName.length() > MAX_NAME_LENGTH
                || fileName.contains("/") || fileName.contains("\\")
                || fileName.contains("\"")
                || hasControlCharacter(fileName)
                || fileName.equals(".") || fileName.equals("..")) {
            throw new GitLabException("VALIDATION_ERROR",
                    "attachments[" + (number - 1) + "]: invalid file name");
        }
    }

    private static boolean hasControlCharacter(String value) {
        return value.codePoints().anyMatch(Character::isISOControl);
    }

    private static int validateContent(IssueAttachment attachment, String fileName, int number) {
        String content = attachment.contentBase64();
        if (content == null || content.isBlank()) {
            throw new GitLabException("VALIDATION_ERROR",
                    "attachments[" + (number - 1) + "]: contentBase64 is required");
        }
        if (content.length() > MAX_BASE64_LENGTH) {
            throw new GitLabException("VALIDATION_ERROR",
                    "attachments[" + (number - 1) + "]: file " + fileName + " exceeds "
                            + (MAX_FILE_BYTES / 1024 / 1024) + " MiB");
        }
        byte[] bytes;
        try {
            bytes = Base64.getDecoder().decode(content);
        } catch (IllegalArgumentException exception) {
            throw new GitLabException("VALIDATION_ERROR",
                    "attachments[" + (number - 1) + "]: contentBase64 must be valid standard base64");
        }
        if (bytes.length == 0) {
            throw new GitLabException("VALIDATION_ERROR",
                    "attachments[" + (number - 1) + "]: empty file");
        }
        String extension = extension(fileName);
        if (BINARY_EXTENSIONS.contains(extension)) {
            validateBinaryHeader(extension, bytes, number);
        } else if (TEXT_EXTENSIONS.contains(extension)) {
            validateText(bytes, number);
        } else {
            throw new GitLabException("VALIDATION_ERROR",
                    "attachments[" + (number - 1) + "]: extension ." + extension + " is not supported");
        }
        return bytes.length;
    }

    private static String extension(String fileName) {
        int dot = fileName.lastIndexOf('.');
        if (dot < 0 || dot == fileName.length() - 1) {
            throw new GitLabException("VALIDATION_ERROR", "File name must include an extension");
        }
        return fileName.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    private static void validateBinaryHeader(String extension, byte[] bytes, int number) {
        boolean matches = switch (extension) {
            case "png" -> startsWith(bytes, new byte[]{(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A});
            case "jpg", "jpeg" -> startsWith(bytes, new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF});
            case "gif" -> startsWith(bytes, "GIF87a".getBytes()) || startsWith(bytes, "GIF89a".getBytes());
            case "webp" -> bytes.length >= 12 && startsWith(bytes, "RIFF".getBytes())
                    && startsWith(bytes, 8, "WEBP".getBytes());
            case "pdf" -> startsWith(bytes, "%PDF-".getBytes());
            default -> false;
        };
        if (!matches) {
            throw new GitLabException("VALIDATION_ERROR",
                    "attachments[" + (number - 1) + "]: content does not match extension ." + extension);
        }
    }

    private static void validateText(byte[] bytes, int number) {
        for (byte value : bytes) {
            if (value == 0) {
                throw new GitLabException("VALIDATION_ERROR",
                        "attachments[" + (number - 1) + "]: text file contains null bytes");
            }
        }
    }

    private static boolean startsWith(byte[] bytes, byte[] prefix) {
        return startsWith(bytes, 0, prefix);
    }

    private static boolean startsWith(byte[] bytes, int offset, byte[] prefix) {
        if (bytes.length < offset + prefix.length) {
            return false;
        }
        for (int index = 0; index < prefix.length; index++) {
            if (bytes[offset + index] != prefix[index]) {
                return false;
            }
        }
        return true;
    }
}
