package com.charging.os;

import java.util.*;
import java.util.stream.Collectors;

final class Sequences {
    static final int LIMIT = 50_000;
    static final String SAMPLE = "0E8AH  0AF4H  0577H  0DBAH  12C5H  07EAH  0C58H  1496H";
    static final List<Integer> BELADY = List.of(1,2,3,4,1,2,5,1,2,3,4,5).stream().map(p -> p << 10).toList();
    static final List<String> TYPES = List.of("均匀随机","局部性","顺序","循环");

    static String hex(int x) {
        return HexFormat.of().withUpperCase().toHexDigits((short)x) + "H";
    }

    static int address(String token) {
        String s = token.strip().toUpperCase(Locale.ROOT);
        if (s.startsWith("0X")) s = s.substring(2);
        if (s.endsWith("H")) s = s.substring(0,s.length()-1);
        if (!s.matches("[0-9A-F]{1,4}"))
            throw new IllegalArgumentException("地址「" + token.substring(0,Math.min(20,token.length())) + "」无效，须为 0000H 至 FFFFH（16 位）");
        return Integer.parseInt(s,16);
    }

    enum Radix {
        HEX("十六进制"), DECIMAL("十进制");
        final String label;
        Radix(String label) { this.label=label; }
        @Override public String toString() { return label; }

        int parseAddress(String token) {
            if (this==HEX) return address(token);
            if (!token.matches("[0-9]{1,5}") || Integer.parseInt(token)>65535)
                throw new IllegalArgumentException("地址「"+token.substring(0,Math.min(20,token.length()))+"」无效，须为 0 至 65535 的十进制整数");
            return Integer.parseInt(token);
        }
    }

    static List<Integer> parse(String text) {
        return parse(text,Radix.HEX);
    }

    static List<Integer> parse(String text,Radix radix) {
        List<Integer> out = new ArrayList<>();
        int line = 0;
        for (String row : text.replace("\uFEFF","").split("\\R")) {
            line++;
            int column=0;
            for (String s : row.split("[\\s,;，；、　]+")) {
                if (s.isBlank()) continue;
                column++;
                if (out.size() >= LIMIT) throw new IllegalArgumentException("最多输入 " + LIMIT + " 条地址");
                try { out.add(radix.parseAddress(s)); }
                catch (IllegalArgumentException e) {
                    throw new IllegalArgumentException("第 "+line+" 行第 "+column+" 项，"+e.getMessage());
                }
            }
        }
        if (out.isEmpty()) throw new IllegalArgumentException("请先输入逻辑地址");
        return List.copyOf(out);
    }

    static String format(List<Integer> data) {
        return data.stream().map(Sequences::hex).collect(Collectors.joining(" "));
    }

    static List<Integer> generate(String type, int count, int lo, int hi, long seed,
                                  int stride, String pages, int percent) {
        if (lo < 0 || hi > 65535 || lo > hi) throw new IllegalArgumentException("地址范围无效");
        if (count < 1 || count > LIMIT || stride < 1 || percent < 0 || percent > 100)
            throw new IllegalArgumentException("请检查长度、步长和热访问比例");
        int first = lo >> 10, last = hi >> 10;
        List<Integer> chosen = new ArrayList<>(), cold = new ArrayList<>();
        if (type.equals("局部性") || type.equals("循环")) {
            for (String token : pages.split("[\\s,，、]+")) {
                if (token.isBlank()) continue;
                if (!token.matches("[0-9]{1,2}") || Integer.parseInt(token)<first || Integer.parseInt(token)>last)
                    throw new IllegalArgumentException("页号须在 " + first + " 至 " + last + " 之间（十进制）");
                chosen.add(Integer.valueOf(token));
            }
            if (chosen.isEmpty()) throw new IllegalArgumentException("请填写页号列表");
            for (int p=first;p<=last;p++) if (!chosen.contains(p)) cold.add(p);
            if (type.equals("局部性") && cold.isEmpty() && percent < 100)
                throw new IllegalArgumentException("热页已覆盖全部页面，请缩小热页集合或设为 100%");
        }
        Random r = new Random(seed);
        List<Integer> out = new ArrayList<>(count);
        for (int i=0;i<count;i++) {
            if (type.equals("均匀随机")) { out.add(r.nextInt(lo,hi+1)); continue; }
            int page = switch (type) {
                case "顺序" -> first + (int)((long)i*stride % (last-first+1));
                case "循环" -> chosen.get(i % chosen.size());
                case "局部性" -> {
                    var pool = r.nextInt(100) < percent ? chosen : cold;
                    yield pool.get(r.nextInt(pool.size()));
                }
                default -> throw new IllegalArgumentException("未知生成策略");
            };
            out.add(r.nextInt(Math.max(lo,page<<10),Math.min(hi+1,(page+1)<<10)));
        }
        return List.copyOf(out);
    }
}
