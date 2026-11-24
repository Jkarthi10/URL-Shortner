package com.urlshortener.url;

/** Who is asking to change a link: owners may edit or delete their own links, admins any link. */
public record Requester(long userId, boolean admin) {
}
