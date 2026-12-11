package com.geofencealert.domain;

/** The result of judging one line on its own: a valid report or a rejection. */
public sealed interface ParsedLine {

    /** 1-based position among the non-empty lines of the request. */
    int line();

    record Valid(int line, Report report) implements ParsedLine {
    }

    record Rejected(int line, RejectionCode code, String detail, String raw) implements ParsedLine {
    }
}
