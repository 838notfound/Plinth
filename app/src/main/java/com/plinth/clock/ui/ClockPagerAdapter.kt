package com.plinth.clock.ui

import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView

class ClockPagerAdapter(
    private val pages: List<View>
) : RecyclerView.Adapter<ClockPagerAdapter.PageViewHolder>() {

    override fun getItemCount(): Int = pages.size

    override fun getItemViewType(position: Int): Int = position

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): PageViewHolder {
        val pageView = pages[viewType]
        pageView.layoutParams = ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        )
        return PageViewHolder(pageView)
    }

    override fun onBindViewHolder(holder: PageViewHolder, position: Int) {
        // Pages are static bound views driven directly by ClockActivity & CalendarPageController.
    }

    class PageViewHolder(view: View) : RecyclerView.ViewHolder(view)
}
