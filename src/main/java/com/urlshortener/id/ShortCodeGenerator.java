package com.urlshortener.id;

/**
 * Produces a new (primary key, public short code) pair:
 * <pre>
 *   id   = Snowflake ID                       (time-ordered: good for the database index)
 *   code = Base62(obfuscate(id)), 11 chars    (looks random: can't be enumerated)
 * </pre>
 */
public class ShortCodeGenerator {

    public static final int CODE_LENGTH = 11;

    private final SnowflakeIdGenerator ids;
    private final IdObfuscator obfuscator;

    public ShortCodeGenerator(SnowflakeIdGenerator ids, IdObfuscator obfuscator) {
        this.ids = ids;
        this.obfuscator = obfuscator;
    }

    public GeneratedCode next() {
        long id = ids.nextId();
        return new GeneratedCode(id, Base62.encode(obfuscator.obfuscate(id), CODE_LENGTH));
    }

    public record GeneratedCode(long id, String code) {
    }
}
