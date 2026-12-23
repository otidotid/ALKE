# ALKE Personal v739 — Health Connect running distance & training evidence

Signed Personal APK (F34C), versionCode 739. Install as an update over v738. Keep your existing data and settings.

- Health Connect: read measured distance for running and treadmill; enrich matching imported history without adding duplicate sessions.
- Runna: distinguish completed in ALKE, partial and recorded/unverified activities from a planned session.
- Coach, Today's Focus, Insights and Fitness Age AI receive recorded training evidence and local Runna completion status.
- Preserve Charge, Effort, Rest and Fitness Age formulas, outdoor VO2 pace qualification and v738 AI cache continuity.
- Includes v737 request spacing/queue and v738 summary cache changes.

After installing, grant Distance in Health Connect, import again, and deploy ALKE-Worker-v739.txt to the existing ALKE Cloud Coach Worker. No D1 reset. The worker cannot infer missing distance that was never recorded by the source app. Runna matching is local; it does not verify interval splits or update the external calendar.

Validation: PersonalRelease build and F34C signature verified, 156 selected Android tests and 23 focused Worker tests passed. Production deployment and physical phone smoke testing remain separate.

Source commit: 1d308e168109f70a824acf9dc120444442dcb4a9
APK SHA-256: 2fb7e39c62ac892e13ad3244a8ca3766bf59d99bc2ebe3e736f26c11f6625b08
