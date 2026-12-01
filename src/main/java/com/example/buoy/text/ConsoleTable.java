package com.example.buoy.text;

import java.util.List;

/**
 * 简单的终端表格：按显示宽度（CJK 占两列）对齐，超长单元格截断。
 */
public final class ConsoleTable {

    private ConsoleTable() {
    }

    public static void print(String[] headers, List<String[]> rows, int[] maxWidths) {
        int n = headers.length;
        int[] widths = new int[n];
        for (int i = 0; i < n; i++) {
            widths[i] = TextKit.displayWidth(headers[i]);
        }
        for (String[] r : rows) {
            for (int i = 0; i < n && i < r.length; i++) {
                String cell = r[i] == null ? "" : r[i];
                widths[i] = Math.max(widths[i], Math.min(maxWidths[i], TextKit.displayWidth(cell)));
            }
        }

        StringBuilder top = new StringBuilder("┌");
        StringBuilder mid = new StringBuilder("├");
        StringBuilder bottom = new StringBuilder("└");
        for (int i = 0; i < n; i++) {
            String dash = "─".repeat(widths[i] + 2);
            top.append(dash).append(i == n - 1 ? "┐" : "┬");
            mid.append(dash).append(i == n - 1 ? "┤" : "┼");
            bottom.append(dash).append(i == n - 1 ? "┘" : "┴");
        }
        System.out.println(top);
        System.out.println(rowLine(headers, widths, maxWidths));
        System.out.println(mid);
        for (String[] r : rows) {
            String[] padded = new String[n];
            for (int i = 0; i < n; i++) {
                String cell = i < r.length && r[i] != null ? r[i] : "";
                padded[i] = TextKit.truncateWidth(cell, maxWidths[i]);
                padded[i] = TextKit.padRight(padded[i], widths[i]);
            }
            System.out.print("│");
            for (String cell : padded) {
                System.out.print(" " + cell + " │");
            }
            System.out.println();
        }
        System.out.println(bottom);
    }

    private static String rowLine(String[] cells, int[] widths, int[] maxWidths) {
        StringBuilder sb = new StringBuilder("│");
        for (int i = 0; i < cells.length; i++) {
            String cell = TextKit.truncateWidth(cells[i], maxWidths[i]);
            sb.append(' ').append(TextKit.padRight(cell, widths[i])).append(" │");
        }
        return sb.toString();
    }
}
