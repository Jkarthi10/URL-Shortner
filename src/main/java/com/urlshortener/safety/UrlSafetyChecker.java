package com.urlshortener.safety;

import java.util.Collection;
import java.util.Map;

/** Asks a reputation service whether URLs are known to be malicious. */
public interface UrlSafetyChecker {

    /** False when no provider is configured; callers then skip the check (and don't mark links as checked). */
    boolean enabled();

    /**
     * @return threat type per unsafe URL (e.g. "SOCIAL_ENGINEERING"); URLs not in the map are safe
     * @throws SafetyCheckUnavailableException if the provider can't be reached or answers with an error
     */
    Map<String, String> findThreats(Collection<String> urls);
}
