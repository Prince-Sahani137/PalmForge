# Slice 8 audit (partial)

## Environment
No Android SDK, device, Termux or OpenCode where these edits were made. Nothing was built or tested.
The owner's build of 0.8 failed: App, Setup, Chat and Bubble were declared twice. The 0.8 archive declares them only in Ui.kt, so a leftover source file is suspected.

## Done in 0.9
Cost statuses and Free only; keys saved as unchecked when model listing fails; manual model ID; all approvals shown; key redacted from provider error bodies.

## Open
Model metadata; persisted credential states; thread and stream-startup review; partial replies on process death; conversation, event and session tables with migration; rename and archive; OpenCode session recovery; OpenCode question prompts; shared ModelRef and credential bridge; approval records; tool output redaction; most of the listed tests.
