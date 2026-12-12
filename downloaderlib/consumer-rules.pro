# Keep rules shipped to apps that use the library.
-keep class com.rahul.downloaderlib.work.DownloadDrainWorker { <init>(...); }
-keep class com.rahul.downloaderlib.work.DownloadJobService { <init>(); }
-keep class com.rahul.downloaderlib.io.DownloaderFileProvider { <init>(); }
