package com.medirag.diagnostic_service.service;

import java.util.*;
import java.util.regex.*;

/** Conservative extraction of explicit numeric table rows. No inferred ranges, flags or units. */
public final class MedicalValueExtractor {
    private MedicalValueExtractor() {}
    public record Value(String testName, String observedValue, String unit, String referenceRange,
                        String laboratoryFlag, String reportDate, String originalRow) {}
    private static final String NUMBER = "[<>≤≥]?\\s*[-+]?\\d+(?:[.,]\\d+)?";
    private static final String UNIT = "[a-zA-Zµμ%][a-zA-Zµμ%0-9^./*_-]{0,19}";
    private static final String RANGE = "[-+]?\\d+(?:[.,]\\d+)?\\s*(?:-|–|to)\\s*[-+]?\\d+(?:[.,]\\d+)?";
    private static final Pattern ROW = Pattern.compile(
            "^([\\p{L}][\\p{L}0-9 ()/_.-]{1,60}?)\\s+(?:\\|\\s*)?(" + NUMBER + ")\\s+(?:\\|\\s*)?("
                    + UNIT + ")\\s+(?:\\|\\s*)?(" + RANGE + ")(?:\\s+(?:\\|\\s*)?(H|L|HIGH|LOW|NORMAL))?\\s*\\|?\\s*$",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern DATE = Pattern.compile("(?im)^\\s*(?:report date|collection date)\\s*[:|]\\s*(\\d{4}-\\d{2}-\\d{2})\\s*$");

    public static List<Value> extract(String text) {
        Matcher date = DATE.matcher(text);
        String printedDate = date.find() ? date.group(1) : null;
        if (date.find()) printedDate = null;
        List<Value> values = new ArrayList<>();
        for(String line:text.split("\\R")) {
            Matcher match = ROW.matcher(line.strip());
            if (match.matches()) values.add(new Value(match.group(1).strip(),match.group(2).strip(),
                    match.group(3),match.group(4),match.group(5),printedDate,line.strip()));
        }
        return values;
    }
}
