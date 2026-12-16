// Adapted from MiracastReceiver (MIT, weekdayjast): dlna/DlnaXmlBuilder.kt and SoapParser.
package com.drivedeck.plugin.castscreen.dlna

import java.util.Locale
import java.util.regex.Pattern

/** UPnP description documents and SOAP helpers for the DLNA media renderer. */
internal object DlnaXml {

    fun deviceDescription(udn: String, name: String, baseUrl: String): String = """<?xml version="1.0" encoding="utf-8"?>
<root xmlns="urn:schemas-upnp-org:device-1-0" xmlns:dlna="urn:schemas-dlna-org:device-1-0">
  <specVersion><major>1</major><minor>0</minor></specVersion>
  <URLBase>$baseUrl</URLBase>
  <device>
    <deviceType>urn:schemas-upnp-org:device:MediaRenderer:1</deviceType>
    <friendlyName>${escape(name)}</friendlyName>
    <manufacturer>DriveDeck</manufacturer>
    <modelDescription>DriveDeck Cast Screen media renderer</modelDescription>
    <modelName>DriveDeck Cast Screen</modelName>
    <modelNumber>1.0</modelNumber>
    <serialNumber>$udn</serialNumber>
    <UDN>uuid:$udn</UDN>
    <dlna:X_DLNADOC>DMR-1.50</dlna:X_DLNADOC>
    <serviceList>
      <service>
        <serviceType>urn:schemas-upnp-org:service:ConnectionManager:1</serviceType>
        <serviceId>urn:upnp-org:serviceId:ConnectionManager</serviceId>
        <SCPDURL>/service/ConnectionManager.xml</SCPDURL>
        <controlURL>/control/ConnectionManager</controlURL>
        <eventSubURL>/event/ConnectionManager</eventSubURL>
      </service>
      <service>
        <serviceType>urn:schemas-upnp-org:service:AVTransport:1</serviceType>
        <serviceId>urn:upnp-org:serviceId:AVTransport</serviceId>
        <SCPDURL>/service/AVTransport.xml</SCPDURL>
        <controlURL>/control/AVTransport</controlURL>
        <eventSubURL>/event/AVTransport</eventSubURL>
      </service>
      <service>
        <serviceType>urn:schemas-upnp-org:service:RenderingControl:1</serviceType>
        <serviceId>urn:upnp-org:serviceId:RenderingControl</serviceId>
        <SCPDURL>/service/RenderingControl.xml</SCPDURL>
        <controlURL>/control/RenderingControl</controlURL>
        <eventSubURL>/event/RenderingControl</eventSubURL>
      </service>
    </serviceList>
  </device>
</root>"""

    private fun arg(name: String, dir: String, v: String) =
        "<argument><name>$name</name><direction>$dir</direction><relatedStateVariable>$v</relatedStateVariable></argument>"

    private fun action(name: String, vararg args: String) =
        "<action><name>$name</name><argumentList>${args.joinToString("")}</argumentList></action>"

    private fun variable(name: String, type: String, events: Boolean = false, extra: String = "") =
        "<stateVariable sendEvents=\"${if (events) "yes" else "no"}\"><name>$name</name><dataType>$type</dataType>$extra</stateVariable>"

    private fun scpd(actions: List<String>, vars: List<String>) = """<?xml version="1.0" encoding="utf-8"?>
<scpd xmlns="urn:schemas-upnp-org:service-1-0">
  <specVersion><major>1</major><minor>0</minor></specVersion>
  <actionList>${actions.joinToString("")}</actionList>
  <serviceStateTable>${vars.joinToString("")}</serviceStateTable>
</scpd>"""

    private val ID = arg("InstanceID", "in", "A_ARG_TYPE_InstanceID")

    val connectionManagerScpd: String by lazy {
        scpd(
            listOf(
                action("GetProtocolInfo", arg("Source", "out", "SourceProtocolInfo"), arg("Sink", "out", "SinkProtocolInfo")),
                action("GetCurrentConnectionIDs", arg("ConnectionIDs", "out", "CurrentConnectionIDs")),
                action(
                    "GetCurrentConnectionInfo",
                    arg("ConnectionID", "in", "A_ARG_TYPE_ConnectionID"),
                    arg("RcsID", "out", "A_ARG_TYPE_RcsID"),
                    arg("AVTransportID", "out", "A_ARG_TYPE_AVTransportID"),
                    arg("ProtocolInfo", "out", "A_ARG_TYPE_ProtocolInfo"),
                    arg("PeerConnectionManager", "out", "A_ARG_TYPE_ConnectionManager"),
                    arg("PeerConnectionID", "out", "A_ARG_TYPE_ConnectionID"),
                    arg("Direction", "out", "A_ARG_TYPE_Direction"),
                    arg("Status", "out", "A_ARG_TYPE_ConnectionStatus"),
                ),
            ),
            listOf(
                variable("SourceProtocolInfo", "string", true),
                variable("SinkProtocolInfo", "string", true),
                variable("CurrentConnectionIDs", "string", true),
                variable("A_ARG_TYPE_ConnectionID", "i4"),
                variable("A_ARG_TYPE_RcsID", "i4"),
                variable("A_ARG_TYPE_AVTransportID", "i4"),
                variable("A_ARG_TYPE_ProtocolInfo", "string"),
                variable("A_ARG_TYPE_ConnectionManager", "string"),
                variable("A_ARG_TYPE_Direction", "string", extra = "<allowedValueList><allowedValue>Input</allowedValue><allowedValue>Output</allowedValue></allowedValueList>"),
                variable("A_ARG_TYPE_ConnectionStatus", "string", extra = "<allowedValueList><allowedValue>OK</allowedValue><allowedValue>Unknown</allowedValue></allowedValueList>"),
            ),
        )
    }

    val avTransportScpd: String by lazy {
        scpd(
            listOf(
                action("SetAVTransportURI", ID, arg("CurrentURI", "in", "AVTransportURI"), arg("CurrentURIMetaData", "in", "AVTransportURIMetaData")),
                action("SetNextAVTransportURI", ID, arg("NextURI", "in", "NextAVTransportURI"), arg("NextURIMetaData", "in", "NextAVTransportURIMetaData")),
                action("Play", ID, arg("Speed", "in", "TransportPlaySpeed")),
                action("Pause", ID),
                action("Stop", ID),
                action("Seek", ID, arg("Unit", "in", "A_ARG_TYPE_SeekMode"), arg("Target", "in", "A_ARG_TYPE_SeekTarget")),
                action(
                    "GetTransportInfo", ID,
                    arg("CurrentTransportState", "out", "TransportState"),
                    arg("CurrentTransportStatus", "out", "TransportStatus"),
                    arg("CurrentSpeed", "out", "TransportPlaySpeed"),
                ),
                action(
                    "GetPositionInfo", ID,
                    arg("Track", "out", "CurrentTrack"),
                    arg("TrackDuration", "out", "CurrentTrackDuration"),
                    arg("TrackMetaData", "out", "CurrentTrackMetaData"),
                    arg("TrackURI", "out", "CurrentTrackURI"),
                    arg("RelTime", "out", "RelativeTimePosition"),
                    arg("AbsTime", "out", "AbsoluteTimePosition"),
                    arg("RelCount", "out", "RelativeCounterPosition"),
                    arg("AbsCount", "out", "AbsoluteCounterPosition"),
                ),
                action(
                    "GetMediaInfo", ID,
                    arg("NrTracks", "out", "NumberOfTracks"),
                    arg("MediaDuration", "out", "CurrentMediaDuration"),
                    arg("CurrentURI", "out", "AVTransportURI"),
                    arg("CurrentURIMetaData", "out", "AVTransportURIMetaData"),
                    arg("NextURI", "out", "NextAVTransportURI"),
                    arg("NextURIMetaData", "out", "NextAVTransportURIMetaData"),
                    arg("PlayMedium", "out", "PlaybackStorageMedium"),
                    arg("RecordMedium", "out", "RecordStorageMedium"),
                    arg("WriteStatus", "out", "RecordMediumWriteStatus"),
                ),
                action("GetCurrentTransportActions", ID, arg("Actions", "out", "CurrentTransportActions")),
                action("GetTransportSettings", ID, arg("PlayMode", "out", "CurrentPlayMode"), arg("RecQualityMode", "out", "CurrentRecordQualityMode")),
            ),
            listOf(
                variable("A_ARG_TYPE_InstanceID", "ui4"),
                variable("A_ARG_TYPE_SeekMode", "string", extra = "<allowedValueList><allowedValue>REL_TIME</allowedValue><allowedValue>ABS_TIME</allowedValue></allowedValueList>"),
                variable("A_ARG_TYPE_SeekTarget", "string"),
                variable("LastChange", "string", true),
                variable("TransportState", "string", extra = "<allowedValueList><allowedValue>STOPPED</allowedValue><allowedValue>PLAYING</allowedValue><allowedValue>PAUSED_PLAYBACK</allowedValue><allowedValue>TRANSITIONING</allowedValue><allowedValue>NO_MEDIA_PRESENT</allowedValue></allowedValueList>"),
                variable("TransportStatus", "string"),
                variable("TransportPlaySpeed", "string"),
                variable("AVTransportURI", "string"),
                variable("AVTransportURIMetaData", "string"),
                variable("NextAVTransportURI", "string"),
                variable("NextAVTransportURIMetaData", "string"),
                variable("CurrentTrack", "ui4"),
                variable("CurrentTrackURI", "string"),
                variable("CurrentTrackMetaData", "string"),
                variable("CurrentTrackDuration", "string"),
                variable("CurrentMediaDuration", "string"),
                variable("RelativeTimePosition", "string"),
                variable("AbsoluteTimePosition", "string"),
                variable("RelativeCounterPosition", "i4"),
                variable("AbsoluteCounterPosition", "i4"),
                variable("NumberOfTracks", "ui4"),
                variable("PlaybackStorageMedium", "string"),
                variable("RecordStorageMedium", "string"),
                variable("RecordMediumWriteStatus", "string"),
                variable("CurrentTransportActions", "string"),
                variable("CurrentPlayMode", "string"),
                variable("CurrentRecordQualityMode", "string"),
            ),
        )
    }

    val renderingControlScpd: String by lazy {
        val ch = arg("Channel", "in", "A_ARG_TYPE_Channel")
        scpd(
            listOf(
                action("GetVolume", ID, ch, arg("CurrentVolume", "out", "Volume")),
                action("SetVolume", ID, ch, arg("DesiredVolume", "in", "Volume")),
                action("GetMute", ID, ch, arg("CurrentMute", "out", "Mute")),
                action("SetMute", ID, ch, arg("DesiredMute", "in", "Mute")),
            ),
            listOf(
                variable("A_ARG_TYPE_InstanceID", "ui4"),
                variable("A_ARG_TYPE_Channel", "string"),
                variable("LastChange", "string", true),
                variable("Volume", "ui2", extra = "<allowedValueRange><minimum>0</minimum><maximum>100</maximum><step>1</step></allowedValueRange>"),
                variable("Mute", "boolean"),
            ),
        )
    }

    /** What we can play: anything over HTTP (VLC / ExoPlayer sort out the format). */
    const val SINK_PROTOCOLS =
        "http-get:*:video/mp4:*,http-get:*:video/x-matroska:*,http-get:*:video/webm:*,http-get:*:video/mpeg:*," +
            "http-get:*:video/x-msvideo:*,http-get:*:video/quicktime:*,http-get:*:video/mp2t:*,http-get:*:video/x-flv:*," +
            "http-get:*:application/vnd.apple.mpegurl:*,http-get:*:application/x-mpegURL:*,http-get:*:application/dash+xml:*," +
            "http-get:*:audio/mpeg:*,http-get:*:audio/mp4:*,http-get:*:audio/aac:*,http-get:*:audio/flac:*,http-get:*:audio/x-flac:*," +
            "http-get:*:audio/wav:*,http-get:*:audio/x-wav:*,http-get:*:audio/ogg:*,http-get:*:video/*:*,http-get:*:audio/*:*"

    fun soapResponse(action: String, content: String, service: String) = """<?xml version="1.0" encoding="utf-8"?>
<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/">
  <s:Body>
    <u:${action}Response xmlns:u="urn:schemas-upnp-org:service:$service:1">$content</u:${action}Response>
  </s:Body>
</s:Envelope>"""

    fun soapFault(code: Int, description: String) = """<?xml version="1.0" encoding="utf-8"?>
<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/">
  <s:Body>
    <s:Fault>
      <faultcode>s:Client</faultcode>
      <faultstring>UPnPError</faultstring>
      <detail>
        <UPnPError xmlns="urn:schemas-upnp-org:control-1-0">
          <errorCode>$code</errorCode>
          <errorDescription>$description</errorDescription>
        </UPnPError>
      </detail>
    </s:Fault>
  </s:Body>
</s:Envelope>"""

    // ------------------------------------------------------------------ parsing

    /** `"urn:schemas-upnp-org:service:AVTransport:1#Play"` → `Play`. */
    fun soapAction(soapActionHeader: String?): String =
        soapActionHeader.orEmpty().trim().trim('"').substringAfterLast('#').trim()

    /** The text of `<tag>` / `<ns:tag>` (CDATA unwrapped), still XML-escaped; "" if absent. */
    fun tag(xml: String, name: String): String {
        val m = Pattern.compile("<(?:[\\w.-]+:)?$name(?:\\s[^>]*)?>(.*?)</(?:[\\w.-]+:)?$name>", Pattern.DOTALL or Pattern.CASE_INSENSITIVE).matcher(xml)
        if (!m.find()) return ""
        val v = m.group(1)?.trim().orEmpty()
        return if (v.startsWith("<![CDATA[") && v.endsWith("]]>")) v.substring(9, v.length - 3).trim() else v
    }

    fun escape(v: String): String = v
        .replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        .replace("\"", "&quot;").replace("'", "&apos;")

    /** One level of XML unescaping (`&amp;` last, so `&amp;lt;` stays `&lt;`). */
    fun unescape(v: String): String = v
        .replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'")
        .replace("&amp;", "&")

    /** `dc:title` from DIDL-Lite metadata (as sent in SOAP: escaped once). */
    fun title(metadataEscaped: String): String? {
        if (metadataEscaped.isBlank()) return null
        val didl = unescape(metadataEscaped)
        return unescape(tag(didl, "title")).trim().takeIf { it.isNotEmpty() }
    }

    fun formatTime(ms: Long): String {
        val s = (ms / 1000).coerceAtLeast(0)
        return String.format(Locale.ROOT, "%02d:%02d:%02d", s / 3600, s / 60 % 60, s % 60)
    }

    /** "H+:MM:SS[.F+]" (or plain seconds) → ms; null if unreadable. */
    fun parseTime(v: String): Long? {
        val t = v.trim()
        if (t.isEmpty()) return null
        val parts = t.split(':')
        return runCatching {
            when (parts.size) {
                3 -> ((parts[0].toLong() * 3600 + parts[1].toLong() * 60) * 1000 + (parts[2].toDouble() * 1000).toLong())
                2 -> (parts[0].toLong() * 60 * 1000 + (parts[1].toDouble() * 1000).toLong())
                1 -> (parts[0].toDouble() * 1000).toLong()
                else -> null
            }
        }.getOrNull()?.coerceAtLeast(0)
    }
}
