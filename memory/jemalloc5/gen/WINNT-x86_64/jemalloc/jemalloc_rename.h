/*
 * Name mangling for public symbols is controlled by --with-mangling and
 * --with-jemalloc-prefix.  With default settings the je_ prefix is stripped by
 * these macro definitions.
 */
#ifndef JEMALLOC_NO_RENAME
#  define je_aligned_alloc je5_aligned_alloc
#  define je_calloc je5_calloc
#  define je_dallocx je5_dallocx
#  define je_free je5_free
#  define je_free_sized je5_free_sized
#  define je_free_aligned_sized je5_free_aligned_sized
#  define je_mallctl je5_mallctl
#  define je_mallctlbymib je5_mallctlbymib
#  define je_mallctlnametomib je5_mallctlnametomib
#  define je_malloc je5_malloc
#  define je_malloc_conf je5_malloc_conf
#  define je_malloc_conf_2_conf_harder je5_malloc_conf_2_conf_harder
#  define je_malloc_message je5_malloc_message
#  define je_malloc_stats_print je5_malloc_stats_print
#  define je_malloc_usable_size je5_malloc_usable_size
#  define je_mallocx je5_mallocx
#  define je_smallocx_ce1d5ef708a4f374d48e7c6dc7a6fc262bfa5284 je5_smallocx_ce1d5ef708a4f374d48e7c6dc7a6fc262bfa5284
#  define je_nallocx je5_nallocx
#  define je_posix_memalign je5_posix_memalign
#  define je_rallocx je5_rallocx
#  define je_realloc je5_realloc
#  define je_sallocx je5_sallocx
#  define je_sdallocx je5_sdallocx
#  define je_xallocx je5_xallocx
#endif
