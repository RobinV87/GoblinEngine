# GoblinGuard — parser resource limits

JsonGuard uses the existing Jackson streaming parser to check strict JSON objects/arrays before application object allocation. Limits include nesting, tokens, document characters, names, strings and number length. Duplicate keys, trailing root values and malformed syntax are rejected. Consumers must bound the bytes before decoding, decode UTF-8 strictly, validate schema and field counts, then parse the exact same immutable text. The guard does not validate application semantics.

XmlGuard is for metadata, not content rendering. It accepts strictly decoded UTF-8 and UTF-16 (including BOM), rejects DTD and entity declarations, blocks external resolution, and bounds SAX depth, element count, attributes and text before a DOM parse of the same text. Existing legacy encodings outside this supported subset are rejected deliberately. It conservatively rejects declaration markers even in comments. Never use this as an HTML sanitizer, WebView security policy or general-purpose XML transformation API.

Defaults are conservative and configurable. Match actual app data budgets, run off the UI thread, retain app-specific schema checks and test representative real backups and EPUBs. Avoid logging untrusted document content and parser exceptions that may contain private data. No existing app or backup format is changed by publishing this library.

Adopt in GoblinReader publication metadata, backup manifests, custom dictionary JSON and Kavita responses first. Then review BookGoblin import and restore boundaries. Browser/Readium HTML sandboxing, RAR parser and image decoding remain separate work.
