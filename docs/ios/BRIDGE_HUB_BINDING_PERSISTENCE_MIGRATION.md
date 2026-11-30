# Windows Hub binding persistence migration

## Public Codable compatibility

`BridgeHubBinding` retains a deprecated `Codable` conformance so existing downstream source that uses generic encoder/decoder constraints continues to compile. The compatibility implementation validates decoded fields through the public initializer and validates the model before encoding.

This conformance is for source-compatible, non-persistence interchange only. A generic `JSONDecoder` parses input before the model can validate it and cannot enforce the persistence boundary's original-byte size limit, nesting bound, duplicate-key rejection or exact schema rules. Do not use generic Codable decoding for untrusted or persisted Hub-binding bytes.

## Persisted values: use the bounded codec

Before (do not use for persisted values):

```swift
let binding = try JSONDecoder().decode(BridgeHubBinding.self, from: storedData)
let storedData = try JSONEncoder().encode(binding)
```

After — rewrite the same legacy slot in place:

```swift
let binding = try BridgeHubBindingPersistence.decode(storedData)
let storedData = try BridgeHubBindingPersistence.encode(binding) // flat v1; direct Codable readers remain compatible
```

For a **new storage slot**, the current public persistence API also writes the flat version-1 format:
```swift
let binding = try BridgeHubBindingPersistence.decode(storedData)
let newSlotData = try BridgeHubBindingPersistence.encode(binding)
```

There is currently no public envelope encoder in `BridgeHubBindingPersistence`. Do not call a method that is not part of the public API or manually assemble an envelope. If a future schema requires the `{schemaVersion, binding}` envelope, add and test a dedicated public encoder before documenting or adopting that format.

`BridgeHubBindingPersistence.decode(_:)` validates the original byte payload before JSON materialization: the byte ceiling, maximum nesting and duplicate decoded member names are preflight checks. Schema/version, envelope shape, exact binding fields and model constraints are checked after JSON parsing. The public `encode(_:)` is the supported flat version-1 writer (six canonical fields plus `schemaVersion: 1`) for existing Codable readers. The bounded decoder accepts both shapes.

The deprecated generic Codable encoder retains the legacy six-field root-object shape. `BridgeHubBindingPersistence.encode(_:)` separately retains the flat version-1 persistence writer contract; use a future envelope encoder for new versioned persistence slots.

## Enclosing records

The bounded decoder accepts one standalone binding payload. Do not pass the complete JSON bytes of an enclosing record to `BridgeHubBindingPersistence.decode`.

If a stored record contains a binding property, apply limits to the **entire original record before parsing or extracting any field**:

1. Enforce a record-specific maximum byte count before creating a snapshot or invoking a JSON parser.
2. Enforce a record-wide maximum nesting depth while scanning the original bytes.
3. Reject duplicate decoded member names across the complete enclosing object.
4. Validate the enclosing record's schema and resolve its declared field-name mapping.
5. Only then preserve the exact raw JSON byte range for the binding value and call `BridgeHubBindingPersistence.decode(_:keyMapping:)` with a complete one-to-one mapping from the stored six field names to the canonical names. The source field name `schemaVersion` is reserved for version metadata and is removed before mapping; it cannot be used as one of the six stored binding-field names. If a legacy record stores a binding field under that name, use an explicit migration path rather than this mapping overload. If the enclosing schema does not declare an exact mapping, reject the record; do not guess aliases.
6. Separately validate the enclosing record's exact allowed fields.

A valid 4 KiB binding slice does not make an oversized or deeply nested enclosing record safe. Do not first round-trip the record through `JSONSerialization`: that can discard duplicate-key evidence before the validator sees it. The standalone codec's 4 KiB and depth-16 limits apply to the binding slice only; choose and enforce independent whole-record limits before extraction. The key-mapping overload validates duplicate keys and resource limits on the original slice before normalizing names. An alternative is to store the binding payload as a separate bounded blob alongside the record metadata.

## Transport DTOs

If an application needs a separate Codable transport type, keep that DTO distinct from `BridgeHubBinding`. Treat its fields as untrusted input and construct a `BridgeHubBinding` only through the validated initializer or bounded persistence decoder. Never pass a DTO directly to the credential store or use it as a trust anchor.

## Downgrade and rollback compatibility

`BridgeHubBindingPersistence.encode(_:)` emits the established **flat version-1 root-object format**: the six canonical binding fields plus `schemaVersion: 1`. This preserves compatibility with existing direct-Codable consumers. New storage slots must use the supported flat version-1 format until a dedicated, tested envelope encoder is added. Do not assume that an envelope writer exists; the bounded decoder's acceptance of envelope input does not imply a public envelope encoder.

If an installation temporarily stores both a flat version-1 copy and an envelope copy for different reader generations, derive both from the same validated `BridgeHubBinding` value and update them in one storage transaction (or one atomic generation/manifest switch). Never update one copy from stale data while the other advances. Record one generation identifier for the pair, verify both read-backs, and retain the prior generation until the new pair is committed. The flat copy must remain available while any direct-Codable or flat-v1 rollback reader may be used.

Before downgrading when **only an envelope copy exists**, read it with `BridgeHubBindingPersistence.decode`, validate the model, then write a flat version-1 record with `BridgeHubBindingPersistence.encode`. Verify that the result has exactly the six canonical binding keys plus `schemaVersion`, and that both the bounded persistence decoder and the legacy Codable decoder read back the same values. Write the flat copy atomically and retain the envelope until read-back and rollback checks succeed. The previous strict persistence reader accepts both flat version-1 and envelope input, but direct-Codable consumers require the flat fields at the root; do not assume envelope compatibility with those consumers.

Call sites constrained to `Codable` remain source-compatible, but should migrate persisted data to `BridgeHubBindingPersistence`. The deprecated conformance exists to avoid an accidental public API break; it does not relax the strict storage boundary.