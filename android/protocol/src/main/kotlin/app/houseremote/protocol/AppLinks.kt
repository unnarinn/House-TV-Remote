package app.houseremote.protocol

/**
 * The link that opens each app, by package name. A Google TV opens an app only with a link that the app itself takes.
 * YouTube, Netflix and Stremio were tried on a real TV. The others are in lists that people have published, which say
 * nothing about newer versions. A TV that has no use for one refuses it.
 */
internal val appLinks =
    mapOf(
        "com.google.android.youtube.tv" to "https://www.youtube.com",
        "com.netflix.ninja" to "https://www.netflix.com/title",
        "com.stremio.one" to "stremio:///",
        "be.rtbf.auvio" to "auvio://",
        "be.vrt.vrtnu" to "vrtnu://vrtnu",
        "com.amazon.amazonvideo.livingroom" to "https://app.primevideo.com",
        "com.apple.atve.androidtv.appletv" to "https://tv.apple.com",
        "com.bamnetworks.mobile.android.gameday.atbat" to "mlbatbat://",
        "com.cbs.ott" to "https://www.paramountplus.com",
        "com.cbs.tve" to "cbs://open/",
        "com.collegehumor.chdropout" to "vhxdropout://",
        "com.crunchyroll.crunchyroid" to "crunchyroll://",
        "com.disney.disneyplus" to "https://www.disneyplus.com",
        "com.google.android.youtube.tvmusic" to "https://music.youtube.com",
        "com.google.android.youtube.tvunplugged" to "https://tv.youtube.com",
        "com.hulu.livingroomplus" to "https://www.hulu.com",
        "com.nbaimd.gametime.nba2011" to "gametime://",
        "com.pbs.video" to "https://www.pbs.org/launchApp",
        "com.peacocktv.peacockandroid" to "https://www.peacocktv.com/deeplink",
        "com.plexapp.android" to "plex://",
        "com.privateinternetaccess.android" to "piavpn://",
        "com.skyshowtime.skyshowtime.google" to "https://www.skyshowtime.com/deeplink",
        "com.spotify.tv.android" to "spotify://",
        "com.surfshark.vpnclient.android" to "https://surfshark.com/locations-ul",
        "com.tubitv" to "https://tubitv.com",
        "com.turner.tbs.android.networkapp" to "watchtbs://",
        "com.valvesoftware.steamlink" to "steamlink://",
        "com.viki.android" to "viki://home",
        "com.wbd.stream" to "https://play.max.com",
        "com.zdf.android.mediathek" to "https://www.zdf.de/filme",
        "de.swr.avp.ard.tv" to "https://www.ardmediathek.de",
        "dk.dr.tvplayer" to "tvrecommendation://app",
        "nl.nlziet" to "nlziet://",
        "nl.rtl.videoland.v2" to "videoland-v2://",
        "no.nrk.tv" to "nrktv://",
        "no.tv2.sumo" to "tv2play://",
        "org.pbskids.video" to "https://pbskids.org/video",
        "se.tv4.tv4playtab" to "tv4play://",
        "tv.arte.plus7" to "arte://display",
        "tv.emby.embyatv" to "embyatv://tv.emby.embyatv/startapp",
        "tv.pluto.android" to "https://pluto.tv/",
        "tv.twitch.android.app" to "twitch://home",
    )
