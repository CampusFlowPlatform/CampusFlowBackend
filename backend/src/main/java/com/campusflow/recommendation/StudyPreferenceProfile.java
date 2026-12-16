package com.campusflow.recommendation;

import java.util.List;

public record StudyPreferenceProfile(List<Preference> preferences) {
    static final StudyPreferenceProfile EMPTY = new StudyPreferenceProfile(List.of());

    public enum Aspect { QUIET, ROOMINESS, POWER, WIFI, AC, COLD, HEAT }

    public enum Direction { PREFER, AVOID }

    public record Preference(Aspect aspect, Direction direction, int strength, List<Long> evidenceReviewIds) { }
}
